package com.example.ui.settings

import android.Manifest
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.BuildConfig
import com.example.PinWakeApplication
import com.example.R
import com.example.data.remote.GitHubReleaseApiService
import com.example.databinding.ActivitySettingsBinding
import com.example.service.PinWakeService
import com.example.ui.dashboard.DashboardViewModel
import com.example.ui.dashboard.UpdateCheckEvent
import com.example.ui.dashboard.UpdateUiState
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import com.example.util.ApkUpdateManager
import com.example.util.AppThemeMode
import com.example.util.BottomNavHelper
import com.example.util.BottomNavTab
import com.example.util.GpsEnforcementHelper
import com.example.util.LanguageManager
import com.example.util.OpenFreeMapStyle
import com.example.util.OpenFreeMapStyles
import com.example.util.PermissionHelper
import com.example.util.PreAlertPreferences
import com.example.util.ThemeManager
import com.example.util.TransitionHelper
import com.example.util.liquidglass.LiquidGlassHelper
import com.example.util.liquidglass.LiquidGlassSettings
import com.example.ui.diagnostics.ErrorDetectorActivity
import com.example.util.diagnostics.AppErrorLogger
import com.example.util.liquidglass.LiquidGlassSpec
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private val apkUpdateManager: ApkUpdateManager by lazy {
        (application as PinWakeApplication).container.apkUpdateManager
    }

    private val viewModel: DashboardViewModel by viewModels {
        val container = (application as PinWakeApplication).container
        DashboardViewModel.Factory(container.repository, container.apkUpdateManager)
    }

    private enum class SettingsPage { INDEX, ALERTS, APPEARANCE, PERMISSIONS, DATA }

    private var pendingInstallApk: File? = null
    private var pendingExportJson: String? = null
    private var isSyncing3dSwitch = false
    private var isSyncingEnforcementSwitches = false
    private var isSyncingLiquidGlassSwitches = false
    private var lastSysTopInset = 0
    private var lastSysBottomInset = 0
    private var showGrantedPerms: Boolean? = null
    private var currentPage: SettingsPage = SettingsPage.INDEX

    private val fineLocationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshPermissionsUi()
        syncTrackingServiceIfPossible()
    }

    private val backgroundLocationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        refreshPermissionsUi()
        if (!granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { startActivity(PermissionHelper.buildAppSettingsIntent(this)) }
        }
    }

    private val notificationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        refreshPermissionsUi()
    }

    private val installPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val pending = pendingInstallApk
        if (pending != null && apkUpdateManager.canRequestPackageInstalls()) {
            pendingInstallApk = null
            apkUpdateManager.launchVerifiedApkInstaller(this, pending)
        }
    }

    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val json = pendingExportJson
        pendingExportJson = null
        if (uri != null && json != null) {
            writeBackupToUri(uri, json)
        }
    }

    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            readAndRestoreBackupFromUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val isDay = !ThemeManager.isNightModeActive(this)
        ThemeManager.applySystemBarIcons(
            this,
            isLightBackground = isDay,
            isLightNavBar = isDay
        )

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleSettingsBack()
            }
        })

        applyInsets()
        setupBottomNav()
        setupControls()
        syncLanguageUi()
        syncThemeUi()
        syncMapStyleUi()
        syncPreAlertUi()
        syncEnforcementSwitchesUi()
        syncLiquidGlassUi()
        refreshPermissionsUi()
        binding.tvSettingsCurrentVersion.text =
            getString(R.string.settings_current_version, BuildConfig.VERSION_NAME)
        binding.tvCatDataValue.text =
            getString(R.string.settings_current_version, BuildConfig.VERSION_NAME)
        binding.tvHeroVersionPill.text =
            getString(R.string.settings_hero_version_pill, BuildConfig.VERSION_NAME)
        binding.tvSettingsFooterVersion.text =
            getString(R.string.settings_footer_version, BuildConfig.VERSION_NAME)
        observeViewModel()

        if (intent.getBooleanExtra(EXTRA_SCROLL_TO_UPDATES, false)) {
            showPage(SettingsPage.DATA)
        } else {
            showPage(SettingsPage.INDEX)
        }
    }

    override fun onResume() {
        super.onResume()
        val isDay = !ThemeManager.isNightModeActive(this)
        ThemeManager.applySystemBarIcons(
            this,
            isLightBackground = isDay,
            isLightNavBar = isDay
        )
        setupBottomNav()
        refreshPermissionsUi()
        syncLanguageUi()
        syncThemeUi()
        syncMapStyleUi()
        syncEnforcementSwitchesUi()
        syncLiquidGlassUi()
        refreshDiagnosticsUi()
        syncTrackingServiceIfPossible()
    }

    private fun setupBottomNav() {
        BottomNavHelper.bind(
            activity = this,
            rootView = binding.root,
            activeTab = BottomNavTab.SETTINGS
        )
    }

    private fun applyInsets() {
        val density = resources.displayMetrics.density
        val baseTopBarPad = binding.settingsTopBar.paddingTop
        val scrollBottomGap = (20f * density).toInt()
        var currentBottomInset = 0
        var currentTopInset = 0

        fun updateScrollTopClearance() {
            val headerH = binding.settingsTopBar.height
            val minHeader = (72f * density).toInt() + currentTopInset
            val targetTop = maxOf(headerH, minHeader) + (10f * density).toInt()
            if (binding.scrollSettings.paddingTop != targetTop) {
                binding.scrollSettings.updatePadding(top = targetTop)
            }
        }

        binding.settingsTopBar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateScrollTopClearance()
        }

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootSettings) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            currentTopInset = sysBars.top
            currentBottomInset = sysBars.bottom
            lastSysTopInset = sysBars.top
            lastSysBottomInset = sysBars.bottom

            val targetTopBarPad = baseTopBarPad + sysBars.top
            if (binding.settingsTopBar.paddingTop != targetTopBarPad) {
                binding.settingsTopBar.updatePadding(top = targetTopBarPad)
            }
            val targetBottomPad = BottomNavHelper.computeOccupiedBottomPx(this, currentBottomInset) + scrollBottomGap
            if (binding.scrollSettings.paddingBottom != targetBottomPad) {
                binding.scrollSettings.updatePadding(bottom = targetBottomPad)
            }

            BottomNavHelper.applyBottomInset(binding.root, sysBars.bottom)
            LiquidGlassHelper.attachOrUpdateTopFadeBlur(
                container = binding.rootSettings,
                topBarView = binding.settingsTopBar,
                sysTopInsetPx = sysBars.top,
                isDark = ThemeManager.isNightModeActive(this)
            )

            updateScrollTopClearance()
            insets
        }
    }

    private fun setupControls() {
        binding.btnSettingsBack.setOnClickListener { handleSettingsBack() }

        listOf(
            binding.btnSettingsBack,
            binding.chipHeroPermStatus,
            binding.chipHeroDiagStatus,
            binding.rowCategoryAlerts,
            binding.rowCategoryAppearance,
            binding.rowCategoryPermissions,
            binding.rowCategoryData,
            binding.rowCategoryDiagnostics,
            binding.optLangEnglish,
            binding.optLangArabic,
            binding.optThemeDark,
            binding.optThemeLight,
            binding.optThemeSystem,
            binding.optSettingsMapDark,
            binding.optSettingsMapLight,
            binding.optPreAlertOff,
            binding.optPreAlert300,
            binding.optPreAlert500,
            binding.optPreAlert1000,
            binding.btnPermFineLocation,
            binding.btnPermBackgroundLocation,
            binding.btnPermNotifications,
            binding.btnPermFullScreen,
            binding.btnPermBattery,
            binding.btnPermDndAccess,
            binding.btnOpenAndroidAppSettings,
            binding.btnSettingsCheckUpdates,
            binding.btnDownloadUpdate,
            binding.btnOpenGithubRelease,
            binding.btnSettingsClearHistory,
            binding.btnExportBackupJson,
            binding.btnImportBackupJson,
            binding.btnToggleGrantedPerms
        ).forEach { TransitionHelper.attachLuxuryPressFeedback(it) }

        binding.chipHeroPermStatus.setOnClickListener { showPage(SettingsPage.PERMISSIONS) }
        binding.chipHeroDiagStatus.setOnClickListener {
            TransitionHelper.startActivitySmooth(this, Intent(this, ErrorDetectorActivity::class.java))
        }
        binding.rowCategoryAlerts.setOnClickListener { showPage(SettingsPage.ALERTS) }
        binding.rowCategoryAppearance.setOnClickListener { showPage(SettingsPage.APPEARANCE) }
        binding.rowCategoryPermissions.setOnClickListener { showPage(SettingsPage.PERMISSIONS) }
        binding.rowCategoryData.setOnClickListener { showPage(SettingsPage.DATA) }
        binding.rowCategoryDiagnostics.setOnClickListener {
            TransitionHelper.startActivitySmooth(this, Intent(this, ErrorDetectorActivity::class.java))
        }

        binding.btnToggleGrantedPerms.setOnClickListener {
            val status = PermissionHelper.checkStatus(this)
            val missingCount = listOf(
                status.hasFineLocation,
                status.hasBackgroundLocation,
                status.hasNotifications,
                status.hasFullScreenIntent,
                status.isBatteryUnrestricted,
                status.hasDndBypassAccess
            ).count { !it }
            val currentlyShowingGranted = showGrantedPerms ?: (missingCount == 0 || missingCount == 6)
            showGrantedPerms = !currentlyShowingGranted
            TransitionHelper.animateLayoutChange(binding.cardSettingsPermissions, 180L)
            refreshPermissionsUi()
        }

        // Language
        binding.optLangEnglish.setOnClickListener {
            if (LanguageManager.getCurrentLanguageCode(this) != "en") {
                LanguageManager.setLanguage(this, "en")
            }
        }
        binding.optLangArabic.setOnClickListener {
            if (LanguageManager.getCurrentLanguageCode(this) != "ar") {
                LanguageManager.setLanguage(this, "ar")
            }
        }

        // App Theme
        binding.optThemeDark.setOnClickListener { selectAppTheme(AppThemeMode.DARK) }
        binding.optThemeLight.setOnClickListener { selectAppTheme(AppThemeMode.LIGHT) }
        binding.optThemeSystem.setOnClickListener { selectAppTheme(AppThemeMode.SYSTEM) }

        // Map Appearance & 3D Buildings
        binding.optSettingsMapDark.setOnClickListener {
            OpenFreeMapStyles.saveStyle(this, OpenFreeMapStyle.GOOGLE_DARK)
            syncMapStyleUi()
        }
        binding.optSettingsMapLight.setOnClickListener {
            OpenFreeMapStyles.saveStyle(this, OpenFreeMapStyle.GOOGLE_LIGHT)
            syncMapStyleUi()
        }
        binding.rowSettings3dBuildings.setOnClickListener {
            binding.switchSettings3dBuildings.toggle()
        }
        binding.switchSettings3dBuildings.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncing3dSwitch) return@setOnCheckedChangeListener
            OpenFreeMapStyles.set3dBuildingsEnabled(this, isChecked)
        }

        // Configurable Early Arrival Warning (Pre-Alert)
        binding.optPreAlertOff.setOnClickListener { updatePreAlertMeters(PreAlertPreferences.PRE_ALERT_OFF) }
        binding.optPreAlert300.setOnClickListener { updatePreAlertMeters(PreAlertPreferences.PRE_ALERT_300M) }
        binding.optPreAlert500.setOnClickListener { updatePreAlertMeters(PreAlertPreferences.PRE_ALERT_500M) }
        binding.optPreAlert1000.setOnClickListener { updatePreAlertMeters(PreAlertPreferences.PRE_ALERT_1000M) }

        // Forced GPS Keep-On & Silent/DND Override
        binding.rowForceGpsKeepOn.setOnClickListener {
            binding.switchForceGpsKeepOn.toggle()
        }
        binding.switchForceGpsKeepOn.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingEnforcementSwitches) return@setOnCheckedChangeListener
            PreAlertPreferences.setForcedGpsKeepOnEnabled(this, isChecked)
            if (isChecked) {
                syncTrackingServiceIfPossible()
                if (!GpsEnforcementHelper.isGpsProviderEnabled(this)) {
                    GpsEnforcementHelper.showEnableGpsDialog(
                        context = this,
                        mandatoryForActiveTracking = viewModel.uiState.value.activeCount > 0
                    )
                }
            }
        }

        binding.rowForceSilentOverride.setOnClickListener {
            binding.switchForceSilentOverride.toggle()
        }
        binding.switchForceSilentOverride.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingEnforcementSwitches) return@setOnCheckedChangeListener
            PreAlertPreferences.setForceSilentOverrideEnabled(this, isChecked)
            if (isChecked && !PermissionHelper.checkStatus(this).hasDndBypassAccess) {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.perm_dnd_access)
                    .setMessage(R.string.settings_force_silent_subtitle)
                    .setPositiveButton(R.string.perm_open_settings) { _, _ ->
                        runCatching {
                            startActivity(PermissionHelper.buildNotificationPolicySettingsIntent())
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }

        binding.rowSmartAdaptivePolling.setOnClickListener {
            binding.switchSmartAdaptivePolling.toggle()
        }
        binding.switchSmartAdaptivePolling.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingEnforcementSwitches) return@setOnCheckedChangeListener
            PreAlertPreferences.setSmartAdaptivePollingEnabled(this, isChecked)
            syncTrackingServiceIfPossible()
        }

        // LiquidGlass Settings (exact AppSettings spec defaults = false)
        binding.rowLiquidGlass.setOnClickListener { binding.switchLiquidGlass.toggle() }
        binding.switchLiquidGlass.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingLiquidGlassSwitches) return@setOnCheckedChangeListener
            LiquidGlassSettings.setLiquidGlassEnabled(this, isChecked)
            applyLiquidGlassLive()
        }

        binding.rowGlassPerformance.setOnClickListener { binding.switchGlassPerformance.toggle() }
        binding.switchGlassPerformance.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingLiquidGlassSwitches) return@setOnCheckedChangeListener
            LiquidGlassSettings.setGlassPerformanceEnabled(this, isChecked)
            applyLiquidGlassLive()
        }

        binding.rowProgressiveBlur.setOnClickListener { binding.switchProgressiveBlur.toggle() }
        binding.switchProgressiveBlur.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingLiquidGlassSwitches) return@setOnCheckedChangeListener
            LiquidGlassSettings.setProgressiveBlurEnabled(this, isChecked)
            applyLiquidGlassLive()
        }

        binding.rowReduceDynamicBlur.setOnClickListener { binding.switchReduceDynamicBlur.toggle() }
        binding.switchReduceDynamicBlur.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingLiquidGlassSwitches) return@setOnCheckedChangeListener
            LiquidGlassSettings.setReduceDynamicBlurEnabled(this, isChecked)
            applyLiquidGlassLive()
        }

        binding.rowReduceAnimation.setOnClickListener { binding.switchReduceAnimation.toggle() }
        binding.switchReduceAnimation.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingLiquidGlassSwitches) return@setOnCheckedChangeListener
            LiquidGlassSettings.setReduceAnimationEnabled(this, isChecked)
            applyLiquidGlassLive()
        }

        // Background Permissions
        binding.btnPermFineLocation.setOnClickListener { requestFineLocation() }
        binding.btnPermBackgroundLocation.setOnClickListener { requestBackgroundLocation() }
        binding.btnPermNotifications.setOnClickListener { requestNotifications() }
        binding.btnPermFullScreen.setOnClickListener {
            runCatching { startActivity(PermissionHelper.buildFullScreenIntentSettings(this)) }
        }
        binding.btnPermBattery.setOnClickListener {
            runCatching { startActivity(PermissionHelper.buildBatteryOptimizationIntent(this)) }
        }
        binding.btnPermDndAccess.setOnClickListener {
            runCatching { startActivity(PermissionHelper.buildNotificationPolicySettingsIntent()) }
        }
        binding.btnOpenAndroidAppSettings.setOnClickListener {
            runCatching { startActivity(PermissionHelper.buildAppSettingsIntent(this)) }
        }

        // App Updates
        binding.btnSettingsCheckUpdates.setOnClickListener {
            Toast.makeText(this, R.string.update_checking, Toast.LENGTH_SHORT).show()
            viewModel.checkForUpdates(manual = true)
        }
        binding.btnDownloadUpdate.setOnClickListener {
            val readyFile = viewModel.updateState.value.downloadedApkFile?.takeIf { it.exists() }
            if (readyFile != null) {
                installDownloadedApk(readyFile)
            } else {
                viewModel.startInAppDownload { apkFile ->
                    installDownloadedApk(apkFile)
                }
            }
        }
        binding.btnOpenGithubRelease.setOnClickListener {
            val url = viewModel.updateState.value.availableUpdate?.releasePageUrl
                ?.takeIf { ApkUpdateManager.isTrustedGitHubHttpsUrl(it) }
                ?: GitHubReleaseApiService.REPO_RELEASES_URL
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        }

        // Trip History Data
        binding.btnSettingsClearHistory.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.dialog_clear_history_title)
                .setMessage(R.string.dialog_clear_history_message)
                .setPositiveButton(R.string.action_confirm_clear) { _, _ ->
                    viewModel.clearHistory()
                    Toast.makeText(this, R.string.settings_history_cleared_toast, Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        // Local JSON Backup & Restore
        binding.btnExportBackupJson.setOnClickListener {
            val preAlert = PreAlertPreferences.getPreAlertDistanceMeters(this)
            viewModel.exportBackupJson(preAlert) { count, json ->
                if (count == 0) {
                    Toast.makeText(this, R.string.backup_export_empty, Toast.LENGTH_SHORT).show()
                    return@exportBackupJson
                }
                pendingExportJson = json
                val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
                exportBackupLauncher.launch("pinwake-backup-$stamp.json")
            }
        }
        binding.btnImportBackupJson.setOnClickListener {
            importBackupLauncher.launch(arrayOf("application/json", "text/*"))
        }

    }

    private fun handleSettingsBack() {
        if (currentPage != SettingsPage.INDEX) {
            showPage(SettingsPage.INDEX)
        } else {
            TransitionHelper.finishSmooth(this)
        }
    }

    private fun showPage(page: SettingsPage) {
        currentPage = page
        TransitionHelper.animateLayoutChange(binding.settingsContentContainer, 210L)
        binding.layoutSettingsIndex.visibility = if (page == SettingsPage.INDEX) View.VISIBLE else View.GONE
        binding.sectionSettingsAlerts.visibility = if (page == SettingsPage.ALERTS) View.VISIBLE else View.GONE
        binding.sectionSettingsAppearance.visibility = if (page == SettingsPage.APPEARANCE) View.VISIBLE else View.GONE
        binding.sectionSettingsPermissions.visibility = if (page == SettingsPage.PERMISSIONS) View.VISIBLE else View.GONE
        binding.sectionSettingsUpdatesData.visibility = if (page == SettingsPage.DATA) View.VISIBLE else View.GONE
        binding.tvSettingsTitle.setText(
            when (page) {
                SettingsPage.INDEX -> R.string.settings_title
                SettingsPage.ALERTS -> R.string.settings_tab_alerts
                SettingsPage.APPEARANCE -> R.string.settings_tab_appearance
                SettingsPage.PERMISSIONS -> R.string.settings_tab_permissions
                SettingsPage.DATA -> R.string.settings_tab_data
            }
        )
        val subRes = when (page) {
            SettingsPage.INDEX -> null
            SettingsPage.ALERTS -> R.string.settings_sub_alerts
            SettingsPage.APPEARANCE -> R.string.settings_sub_appearance
            SettingsPage.PERMISSIONS -> R.string.settings_sub_permissions
            SettingsPage.DATA -> R.string.settings_sub_data
        }
        if (subRes != null) {
            binding.tvSettingsHeaderSubtitle.setText(subRes)
            binding.tvSettingsHeaderSubtitle.visibility = View.VISIBLE
        } else {
            binding.tvSettingsHeaderSubtitle.visibility = View.GONE
        }
        binding.scrollSettings.scrollTo(0, 0)
    }

    private fun refreshDiagnosticsUi() {
        lifecycleScope.launch {
            val count = withContext(Dispatchers.IO) {
                AppErrorLogger.countActionableErrors(applicationContext)
            }
            if (isDestroyed || isFinishing) return@launch
            if (count > 0) {
                val label = getString(R.string.settings_summary_diagnostics_issues, count)
                binding.tvCatDiagnosticsValue.text = label
                binding.tvCatDiagnosticsValue.setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.uber_red))
                binding.tvHeroDiagLabel.text = label
                binding.ivHeroDiagDot.setBackgroundResource(R.drawable.bg_badge_rose)
            } else {
                binding.tvCatDiagnosticsValue.setText(R.string.settings_summary_diagnostics_ok)
                binding.tvCatDiagnosticsValue.setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.uber_green))
                binding.tvHeroDiagLabel.setText(R.string.settings_summary_diagnostics_ok)
                binding.ivHeroDiagDot.setBackgroundResource(R.drawable.bg_badge_emerald)
            }
        }
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.uiState
                        .distinctUntilChangedBy { it.recentTrips.size }
                        .collect { state ->
                            val count = state.recentTrips.size
                            if (count == 0) {
                                binding.tvSettingsHistoryCount.setText(R.string.settings_history_empty)
                                binding.btnSettingsClearHistory.isEnabled = false
                                binding.btnSettingsClearHistory.alpha = 0.45f
                            } else {
                                binding.tvSettingsHistoryCount.text =
                                    getString(R.string.settings_history_count, count)
                                binding.btnSettingsClearHistory.isEnabled = true
                                binding.btnSettingsClearHistory.alpha = 1f
                            }
                        }
                }
                launch {
                    viewModel.updateState.collect { update ->
                        renderUpdateState(update)
                    }
                }
                launch {
                    viewModel.updateEvent.collect { event ->
                        when (event) {
                            is UpdateCheckEvent.UpToDate -> {
                                Toast.makeText(
                                    this@SettingsActivity,
                                    getString(R.string.update_up_to_date, BuildConfig.VERSION_NAME),
                                    Toast.LENGTH_SHORT
                                ).show()
                                viewModel.consumeUpdateEvent()
                            }
                            is UpdateCheckEvent.Failed -> {
                                Toast.makeText(
                                    this@SettingsActivity,
                                    R.string.update_check_failed,
                                    Toast.LENGTH_SHORT
                                ).show()
                                viewModel.consumeUpdateEvent()
                            }
                            is UpdateCheckEvent.UpdateFound -> {
                                viewModel.consumeUpdateEvent()
                            }
                            null -> Unit
                        }
                    }
                }
            }
        }
    }

    private fun syncLanguageUi() {
        val isArabic = LanguageManager.getCurrentLanguageCode(this) == "ar"
        applySelectionPillStyle(binding.optLangEnglish, selected = !isArabic)
        applySelectionPillStyle(binding.optLangArabic, selected = isArabic)
        updateAppearanceCategoryBadge()
    }

    private fun selectAppTheme(mode: AppThemeMode) {
        val current = ThemeManager.getSavedThemeMode(this)
        if (current == mode) return
        ThemeManager.saveThemeMode(this, mode, syncMapStyle = true)
        syncThemeUi()
        syncMapStyleUi()
        val isDay = !ThemeManager.isNightModeActive(this)
        ThemeManager.applySystemBarIcons(
            this,
            isLightBackground = isDay,
            isLightNavBar = isDay
        )
    }

    private fun syncThemeUi() {
        val mode = ThemeManager.getSavedThemeMode(this)
        applySelectionPillStyle(binding.optThemeDark, selected = mode == AppThemeMode.DARK)
        applySelectionPillStyle(binding.optThemeLight, selected = mode == AppThemeMode.LIGHT)
        applySelectionPillStyle(binding.optThemeSystem, selected = mode == AppThemeMode.SYSTEM)
        updateAppearanceCategoryBadge()
    }

    private fun updateAppearanceCategoryBadge() {
        val themeLabel = when (ThemeManager.getSavedThemeMode(this)) {
            AppThemeMode.DARK -> getString(R.string.theme_dark)
            AppThemeMode.LIGHT -> getString(R.string.theme_light)
            AppThemeMode.SYSTEM -> getString(R.string.theme_system)
        }
        val langTag = if (LanguageManager.getCurrentLanguageCode(this) == "ar") "AR" else "EN"
        binding.tvCatAppearanceValue.text = "$themeLabel · $langTag"
    }

    private fun syncMapStyleUi() {
        val style = OpenFreeMapStyles.getSavedStyle(this)
        val enable3d = OpenFreeMapStyles.is3dBuildingsEnabled(this)

        applySelectionPillStyle(
            binding.optSettingsMapDark,
            selected = style == OpenFreeMapStyle.GOOGLE_DARK
        )
        applySelectionPillStyle(
            binding.optSettingsMapLight,
            selected = style == OpenFreeMapStyle.GOOGLE_LIGHT
        )

        isSyncing3dSwitch = true
        binding.switchSettings3dBuildings.isChecked = enable3d
        isSyncing3dSwitch = false
    }

    private fun updatePreAlertMeters(meters: Int) {
        PreAlertPreferences.setPreAlertDistanceMeters(this, meters)
        syncPreAlertUi()
        syncTrackingServiceIfPossible()
    }

    private fun syncPreAlertUi() {
        val selected = PreAlertPreferences.getPreAlertDistanceMeters(this)
        applySelectionPillStyle(binding.optPreAlertOff, selected == PreAlertPreferences.PRE_ALERT_OFF)
        applySelectionPillStyle(binding.optPreAlert300, selected == PreAlertPreferences.PRE_ALERT_300M)
        applySelectionPillStyle(binding.optPreAlert500, selected == PreAlertPreferences.PRE_ALERT_500M)
        applySelectionPillStyle(binding.optPreAlert1000, selected == PreAlertPreferences.PRE_ALERT_1000M)
        binding.tvCatAlertsValue.text = when (selected) {
            PreAlertPreferences.PRE_ALERT_300M -> getString(R.string.pre_alert_300m)
            PreAlertPreferences.PRE_ALERT_500M -> getString(R.string.pre_alert_500m)
            PreAlertPreferences.PRE_ALERT_1000M -> getString(R.string.pre_alert_1km)
            else -> getString(R.string.pre_alert_off)
        }
    }

    private fun syncEnforcementSwitchesUi() {
        isSyncingEnforcementSwitches = true
        binding.switchForceGpsKeepOn.isChecked = PreAlertPreferences.isForcedGpsKeepOnEnabled(this)
        binding.switchForceSilentOverride.isChecked = PreAlertPreferences.isForceSilentOverrideEnabled(this)
        binding.switchSmartAdaptivePolling.isChecked = PreAlertPreferences.isSmartAdaptivePollingEnabled(this)
        isSyncingEnforcementSwitches = false
    }

    private fun syncLiquidGlassUi() {
        val snap = LiquidGlassSettings.getSnapshot(this)
        val isArabic = LanguageManager.getCurrentLanguageCode(this) == "ar"
        binding.tvLiquidGlassCapability.text = LiquidGlassHelper.capabilitySummary(isArabic)
        isSyncingLiquidGlassSwitches = true
        binding.switchLiquidGlass.isChecked = snap.liquidGlass
        binding.switchGlassPerformance.isChecked = snap.glassPerformance
        binding.switchProgressiveBlur.isChecked = snap.progressiveBlur
        binding.switchReduceDynamicBlur.isChecked = snap.reduceDynamicBlur
        binding.switchReduceAnimation.isChecked = snap.reduceAnimation
        isSyncingLiquidGlassSwitches = false

        val subEnabled = snap.liquidGlass
        listOf(
            binding.rowGlassPerformance,
            binding.rowProgressiveBlur,
            binding.rowReduceDynamicBlur,
            binding.rowReduceAnimation
        ).forEach { row ->
            row.isEnabled = subEnabled
            row.isClickable = subEnabled
            row.alpha = if (subEnabled) 1f else 0.55f
        }
        listOf(
            binding.switchGlassPerformance,
            binding.switchProgressiveBlur,
            binding.switchReduceDynamicBlur,
            binding.switchReduceAnimation
        ).forEach { sw ->
            sw.isEnabled = subEnabled
        }

        val isDark = ThemeManager.isNightModeActive(this)
        binding.liquidGlassPreviewView.refresh(snap, isDark)
        binding.tvLiquidGlassPreviewMode.text = when {
            !snap.liquidGlass -> getString(R.string.liquid_glass_mode_off)
            snap.isLensEnabled -> getString(R.string.liquid_glass_mode_agsl)
            snap.isDynamicBlurEnabled && snap.glassPerformance -> getString(R.string.liquid_glass_mode_frost)
            snap.isDynamicBlurEnabled -> getString(R.string.liquid_glass_mode_blur)
            snap.reduceDynamicBlur -> getString(R.string.liquid_glass_mode_tint)
            else -> getString(R.string.liquid_glass_mode_fallback)
        }

        applyLiquidGlassCardSurface()
    }

    private fun applyLiquidGlassLive() {
        syncLiquidGlassUi()
        setupBottomNav()
        BottomNavHelper.applyBottomInset(binding.root, lastSysBottomInset)
        LiquidGlassHelper.attachOrUpdateTopFadeBlur(
            container = binding.rootSettings,
            topBarView = binding.settingsTopBar,
            sysTopInsetPx = lastSysTopInset,
            isDark = ThemeManager.isNightModeActive(this)
        )
    }

    private fun applyLiquidGlassCardSurface() {
        val isDark = ThemeManager.isNightModeActive(this)
        if (LiquidGlassSettings.isLiquidGlassEnabled(this)) {
            LiquidGlassHelper.applySurface(
                view = binding.cardSettingsLiquidGlass,
                isDark = isDark,
                cornerRadiusDp = 24f,
                shadowSpec = LiquidGlassSpec.ShadowSpec.Default
            )
        } else {
            LiquidGlassHelper.resetSurface(
                view = binding.cardSettingsLiquidGlass,
                fallbackBackgroundRes = R.drawable.bg_settings_luxury_card
            )
        }
    }

    private fun writeBackupToUri(uri: Uri, json: String) {
        lifecycleScope.launch {
            val success = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { writer ->
                        writer.write(json)
                    } ?: error("Cannot open output stream")
                }.isSuccess
            }
            if (success) {
                val count = viewModel.uiState.value.alarms.size
                Toast.makeText(
                    this@SettingsActivity,
                    getString(R.string.backup_export_success, count),
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                Toast.makeText(
                    this@SettingsActivity,
                    R.string.backup_import_failed,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun readAndRestoreBackupFromUri(uri: Uri) {
        lifecycleScope.launch {
            val readOutcome = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                        val limit = com.example.util.BackupManager.MAX_BACKUP_JSON_CHARS
                        val buf = CharArray(limit + 1)
                        var total = 0
                        while (total <= limit) {
                            val read = reader.read(buf, total, buf.size - total)
                            if (read == -1) break
                            total += read
                        }
                        if (total > limit) {
                            null to true
                        } else {
                            String(buf, 0, total) to false
                        }
                    } ?: (null to false)
                }.getOrElse { null to false }
            }
            val (rawJson, tooLarge) = readOutcome
            if (tooLarge) {
                Toast.makeText(
                    this@SettingsActivity,
                    R.string.backup_file_too_large,
                    Toast.LENGTH_SHORT
                ).show()
                return@launch
            }
            if (rawJson.isNullOrBlank()) {
                Toast.makeText(
                    this@SettingsActivity,
                    R.string.backup_import_failed,
                    Toast.LENGTH_SHORT
                ).show()
                return@launch
            }
            viewModel.importBackupJson(rawJson) { result ->
                result.onSuccess { outcome ->
                    if (outcome.restoredPreAlertMeters != null) {
                        PreAlertPreferences.setPreAlertDistanceMeters(
                            this@SettingsActivity,
                            outcome.restoredPreAlertMeters
                        )
                        syncPreAlertUi()
                    }
                    if (outcome.hasAnyActiveAlarms && !PermissionHelper.hasTrackingLocation(this@SettingsActivity)) {
                        Toast.makeText(
                            this@SettingsActivity,
                            R.string.backup_import_needs_location,
                            Toast.LENGTH_LONG
                        ).show()
                        requestFineLocation()
                    } else {
                        syncTrackingServiceIfPossible()
                        Toast.makeText(
                            this@SettingsActivity,
                            getString(R.string.backup_import_success, outcome.importedCount),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }.onFailure {
                    Toast.makeText(
                        this@SettingsActivity,
                        R.string.backup_import_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun applySelectionPillStyle(view: TextView, selected: Boolean) {
        if (selected) {
            view.setBackgroundResource(R.drawable.bg_luxury_glass_pill_active)
            view.setTextColor(ContextCompat.getColor(this, R.color.uber_cta_ink))
        } else {
            view.background = null
            view.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        }
    }

    private fun refreshPermissionsUi() {
        val status = PermissionHelper.checkStatus(this)
        val states = listOf(
            status.hasFineLocation,
            status.hasBackgroundLocation,
            status.hasNotifications,
            status.hasFullScreenIntent,
            status.isBatteryUnrestricted,
            status.hasDndBypassAccess
        )
        val totalCount = states.size
        val missingCount = states.count { !it }
        val grantedCount = totalCount - missingCount

        binding.tvPermHealthScore.text =
            getString(R.string.settings_perm_score_format, grantedCount, totalCount)
        binding.tvCatPermissionsValue.text = "$grantedCount/$totalCount"
        binding.tvCatPermissionsValue.setTextColor(
            ContextCompat.getColor(
                this,
                if (missingCount == 0) R.color.uber_green else R.color.uber_amber_ink
            )
        )
        binding.tvHeroPermLabel.text = "$grantedCount/$totalCount"
        binding.ivHeroPermDot.setBackgroundResource(
            if (missingCount == 0) R.drawable.bg_badge_emerald else R.drawable.bg_badge_amber
        )
        if (binding.progressPermHealth.max != totalCount) {
            binding.progressPermHealth.max = totalCount
        }
        if (binding.progressPermHealth.progress != grantedCount) {
            binding.progressPermHealth.setProgressCompat(grantedCount, true)
        }
        binding.progressPermHealth.setIndicatorColor(
            ContextCompat.getColor(
                this,
                if (missingCount == 0) R.color.uber_green else R.color.uber_amber
            )
        )

        if (missingCount == 0) {
            binding.tvSettingsPermSummaryBadge.setText(R.string.settings_perm_all_ready)
            binding.tvSettingsPermSummaryBadge.setBackgroundResource(R.drawable.bg_badge_emerald)
            binding.tvSettingsPermSummaryBadge.setTextColor(
                ContextCompat.getColor(this, R.color.uber_green)
            )
        } else {
            binding.tvSettingsPermSummaryBadge.text =
                getString(R.string.settings_perm_needed, missingCount)
            binding.tvSettingsPermSummaryBadge.setBackgroundResource(R.drawable.bg_badge_amber)
            binding.tvSettingsPermSummaryBadge.setTextColor(
                ContextCompat.getColor(this, R.color.uber_amber_ink)
            )
        }

        val showGranted = showGrantedPerms ?: (missingCount == 0 || missingCount == totalCount)
        if (grantedCount in 1 until totalCount) {
            binding.btnToggleGrantedPerms.visibility = View.VISIBLE
            binding.btnToggleGrantedPerms.text = if (showGranted) {
                getString(R.string.settings_perm_hide_granted)
            } else {
                getString(R.string.settings_perm_show_granted, grantedCount)
            }
        } else {
            binding.btnToggleGrantedPerms.visibility = View.GONE
        }

        updatePermissionRow(binding.rowPermFineLocation, binding.btnPermFineLocation, status.hasFineLocation, showGranted)
        updatePermissionRow(binding.rowPermBackgroundLocation, binding.btnPermBackgroundLocation, status.hasBackgroundLocation, showGranted)
        updatePermissionRow(binding.rowPermNotifications, binding.btnPermNotifications, status.hasNotifications, showGranted)
        updatePermissionRow(binding.rowPermFullScreen, binding.btnPermFullScreen, status.hasFullScreenIntent, showGranted)
        updatePermissionRow(binding.rowPermBattery, binding.btnPermBattery, status.isBatteryUnrestricted, showGranted)
        updatePermissionRow(binding.rowPermDndAccess, binding.btnPermDndAccess, status.hasDndBypassAccess, showGranted)
    }

    private fun updatePermissionRow(
        row: View,
        button: TextView,
        granted: Boolean,
        showGranted: Boolean
    ) {
        row.visibility = if (granted && !showGranted) View.GONE else View.VISIBLE
        if (granted) {
            button.setText(R.string.perm_status_granted)
            button.setBackgroundResource(R.drawable.bg_badge_emerald)
            button.setTextColor(ContextCompat.getColor(this, R.color.uber_green))
            button.isEnabled = false
        } else {
            button.setText(R.string.perm_status_grant)
            button.setBackgroundResource(R.drawable.bg_badge_amber)
            button.setTextColor(ContextCompat.getColor(this, R.color.uber_amber_ink))
            button.isEnabled = true
        }
    }

    private fun renderUpdateState(update: UpdateUiState) {
        val info = update.availableUpdate
        val wasVisible = binding.cardSettingsUpdateAvailable.visibility == View.VISIBLE
        if (info == null) {
            if (wasVisible) {
                TransitionHelper.animateLayoutChange(binding.cardSettingsUpdates, 180L)
            }
            binding.cardSettingsUpdateAvailable.visibility = View.GONE
            return
        }

        if (!wasVisible) {
            TransitionHelper.animateLayoutChange(binding.cardSettingsUpdates, 210L)
        }
        binding.cardSettingsUpdateAvailable.visibility = View.VISIBLE
        binding.tvUpdateTagMono.text = info.tagName
        binding.tvUpdateTitle.text = getString(R.string.update_card_title, info.versionName)

        val sizeMb = info.apkAsset.size / (1024.0 * 1024.0)
        binding.tvUpdateSubtitle.text = getString(R.string.update_card_subtitle_size, sizeMb)

        if (info.releaseNotes.isNotBlank()) {
            binding.tvUpdateNotes.visibility = View.VISIBLE
            binding.tvUpdateNotes.text = info.releaseNotes
        } else {
            binding.tvUpdateNotes.visibility = View.GONE
        }

        if (update.isDownloading) {
            binding.progressUpdateDownload.visibility = View.VISIBLE
            binding.progressUpdateDownload.isIndeterminate = update.downloadPercent == 0
            if (binding.progressUpdateDownload.progress != update.downloadPercent) {
                binding.progressUpdateDownload.setProgressCompat(update.downloadPercent, true)
            }
            binding.tvUpdateProgress.visibility = View.VISIBLE
            binding.tvUpdateProgress.text = getString(
                R.string.update_downloading,
                update.downloadPercent,
                update.downloadedMb,
                update.totalMb
            )
            binding.btnDownloadUpdate.isEnabled = false
            binding.btnDownloadUpdate.alpha = 0.65f
        } else {
            binding.progressUpdateDownload.visibility = View.GONE
            binding.tvUpdateProgress.visibility =
                if (update.errorMessage != null) View.VISIBLE else View.GONE
            if (update.errorMessage != null) {
                binding.tvUpdateProgress.text = update.errorMessage
            }
            binding.btnDownloadUpdate.isEnabled = true
            binding.btnDownloadUpdate.alpha = 1f
            binding.btnDownloadUpdate.setText(
                if (update.downloadedApkFile != null) R.string.update_btn_install
                else R.string.update_btn_download
            )
        }
    }

    private fun requestFineLocation() {
        fineLocationLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        )
    }

    private fun requestBackgroundLocation() {
        val status = PermissionHelper.checkStatus(this)
        if (!status.hasFineLocation) {
            requestFineLocation()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.perm_background_location)
                .setMessage(R.string.perm_rationale_background)
                .setPositiveButton(R.string.perm_status_grant) { _, _ ->
                    backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                }
                .setNegativeButton(R.string.perm_open_settings) { _, _ ->
                    startActivity(PermissionHelper.buildAppSettingsIntent(this))
                }
                .show()
        }
    }

    private fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun syncTrackingServiceIfPossible() {
        if (PermissionHelper.hasTrackingLocation(this) && viewModel.uiState.value.activeCount > 0) {
            PinWakeService.startOrSync(this)
        }
    }

    private fun installDownloadedApk(apkFile: File) {
        apkUpdateManager.launchInstallFlow(
            activity = this,
            apkFile = apkFile,
            releasePageUrl = viewModel.updateState.value.availableUpdate?.releasePageUrl,
            onPendingApk = { pendingInstallApk = it },
            onLaunchPermissionSettings = { installPermissionLauncher.launch(it) }
        )
    }

    companion object {
        const val EXTRA_SCROLL_TO_UPDATES = "extra_scroll_to_updates"
    }
}
