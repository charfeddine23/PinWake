package com.example.ui.settings

import android.Manifest
import android.view.View
import android.widget.FrameLayout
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
import androidx.core.widget.NestedScrollView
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
import android.graphics.Color
import com.example.util.ApkUpdateManager
import com.example.util.AppThemeMode
import com.example.util.BottomNavHelper
import com.example.util.BottomNavTab
import com.example.util.GpsEnforcementHelper
import com.example.util.LanguageManager
import com.example.util.LiquidGlassOptics
import com.example.util.OpenFreeMapStyle
import com.example.util.OpenFreeMapStyles
import com.example.util.PermissionHelper
import com.example.util.PreAlertPreferences
import com.example.util.ThemeManager
import com.example.util.TransitionHelper
import com.example.util.setupLiquidGlass
import com.example.util.updateLiquidGlassOptics
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import eightbitlab.com.blurview.BlurView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private val apkUpdateManager: ApkUpdateManager by lazy {
        (application as PinWakeApplication).container.apkUpdateManager
    }

    private val viewModel: DashboardViewModel by viewModels {
        val container = (application as PinWakeApplication).container
        DashboardViewModel.Factory(container.repository, container.apkUpdateManager)
    }

    private var pendingInstallApk: File? = null
    private var pendingExportJson: String? = null
    private var isSyncing3dSwitch = false
    private var isSyncingEnforcementSwitches = false
    private var isSyncingLiquidGlassSwitch = false
    private var isSyncingOpticsSliders = false
    private var opticsState = LiquidGlassOptics()
    private var currentActiveTab: TextView? = null
    private var showGrantedPerms: Boolean? = null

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
            startActivity(PermissionHelper.buildAppSettingsIntent(this))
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
            launchApkInstaller(pending)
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
        ThemeManager.applySystemBarIcons(
            this,
            isLightBackground = false,
            isLightNavBar = !ThemeManager.isNightModeActive(this)
        )

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                TransitionHelper.finishSmooth(this@SettingsActivity)
            }
        })

        applyInsets()
        setupLiquidGlassUi()
        setupControls()
        syncLanguageUi()
        syncThemeAndGlassUi()
        syncMapStyleUi()
        syncPreAlertUi()
        syncEnforcementSwitchesUi()
        refreshPermissionsUi()
        binding.tvSettingsCurrentVersion.text =
            getString(R.string.settings_current_version, BuildConfig.VERSION_NAME)
        observeViewModel()

        val initialTab = if (intent.getBooleanExtra(EXTRA_SCROLL_TO_UPDATES, false)) {
            binding.tabSettingsData
        } else {
            binding.tabSettingsAlerts
        }
        selectSettingsTab(initialTab, animate = false)
    }

    override fun onResume() {
        super.onResume()
        ThemeManager.applySystemBarIcons(
            this,
            isLightBackground = false,
            isLightNavBar = !ThemeManager.isNightModeActive(this)
        )
        setupLiquidGlassUi()
        refreshPermissionsUi()
        syncLanguageUi()
        syncThemeAndGlassUi()
        syncMapStyleUi()
        syncEnforcementSwitchesUi()
        syncTrackingServiceIfPossible()
    }

    private fun setupLiquidGlassUi() {
        opticsState = PreAlertPreferences.getLiquidGlassOptics(this)
        BottomNavHelper.bind(
            activity = this,
            rootView = binding.root,
            blurTarget = binding.blurTargetSettings,
            activeTab = BottomNavTab.SETTINGS
        )
        binding.previewGlassLens.setupLiquidGlass(
            blurTarget = binding.previewBlurTarget,
            glassBackgroundRes = R.drawable.glass_card,
            fallbackBackgroundRes = R.drawable.bg_alarm_card_luxury_active,
            useDynamicCornerOutline = true,
            isPureBackdropLens = true,
            optics = opticsState
        )
    }

    private fun applyInsets() {
        val density = resources.displayMetrics.density
        val baseTopBarPad = binding.settingsTopBar.paddingTop
        val baseScrollBottom = (104f * density).toInt()
        val baseDockBottom = (14f * density).toInt()
        var currentBottomInset = 0
        var currentTopInset = 0

        fun updateScrollTopClearance() {
            val headerH = binding.settingsTopBar.height
            val minHeader = (126f * density).toInt() + currentTopInset
            val targetTop = maxOf(headerH, minHeader) + (8f * density).toInt()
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

            binding.settingsTopBar.updatePadding(top = baseTopBarPad + sysBars.top)
            binding.scrollSettings.updatePadding(bottom = baseScrollBottom + currentBottomInset)

            binding.root.findViewById<View>(R.id.bottomNavDock)?.let { dock ->
                val dockParams = dock.layoutParams as? FrameLayout.LayoutParams
                val targetDockMargin = baseDockBottom + sysBars.bottom
                if (dockParams != null && dockParams.bottomMargin != targetDockMargin) {
                    dockParams.bottomMargin = targetDockMargin
                    dock.layoutParams = dockParams
                }
            }

            updateScrollTopClearance()
            insets
        }
    }

    private fun setupControls() {
        binding.btnSettingsBack.setOnClickListener { TransitionHelper.finishSmooth(this) }

        listOf(
            binding.btnSettingsBack,
            binding.tabSettingsAlerts,
            binding.tabSettingsPermissions,
            binding.tabSettingsAppearance,
            binding.tabSettingsData,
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
            binding.btnToggleGrantedPerms,
            binding.btnResetOptics
        ).forEach { TransitionHelper.attachLuxuryPressFeedback(it) }

        binding.tabSettingsAlerts.setOnClickListener {
            selectSettingsTab(binding.tabSettingsAlerts, animate = true)
        }
        binding.tabSettingsPermissions.setOnClickListener {
            selectSettingsTab(binding.tabSettingsPermissions, animate = true)
        }
        binding.tabSettingsAppearance.setOnClickListener {
            selectSettingsTab(binding.tabSettingsAppearance, animate = true)
        }
        binding.tabSettingsData.setOnClickListener {
            selectSettingsTab(binding.tabSettingsData, animate = true)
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

        // App Theme & Liquid Glass Blur
        binding.optThemeDark.setOnClickListener { selectAppTheme(AppThemeMode.DARK) }
        binding.optThemeLight.setOnClickListener { selectAppTheme(AppThemeMode.LIGHT) }
        binding.optThemeSystem.setOnClickListener { selectAppTheme(AppThemeMode.SYSTEM) }

        binding.rowSettingsLiquidGlass.setOnClickListener {
            binding.switchLiquidGlass.toggle()
        }
        binding.switchLiquidGlass.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingLiquidGlassSwitch) return@setOnCheckedChangeListener
            PreAlertPreferences.setLiquidGlassEnabled(this, isChecked)
            setupLiquidGlassUi()
            syncThemeAndGlassUi()
            highlightQuickJumpTab(currentActiveTab ?: binding.tabSettingsAlerts)
        }

        setupOpticsShaderControls()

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

        binding.rowBatterySaver.setOnClickListener {
            binding.switchBatterySaver.toggle()
        }
        binding.switchBatterySaver.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingEnforcementSwitches) return@setOnCheckedChangeListener
            PreAlertPreferences.setBatterySaverEnabled(this, isChecked)
            syncTrackingServiceIfPossible()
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
            viewModel.startInAppDownload { apkFile ->
                installDownloadedApk(apkFile)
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
            viewModel.clearHistory()
            Toast.makeText(this, R.string.settings_history_cleared_toast, Toast.LENGTH_SHORT).show()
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

    private fun observeViewModel() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.uiState.collect { state ->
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
    }

    private fun selectAppTheme(mode: AppThemeMode) {
        val current = ThemeManager.getSavedThemeMode(this)
        if (current == mode) return
        ThemeManager.saveThemeMode(this, mode, syncMapStyle = true)
        syncThemeAndGlassUi()
        syncMapStyleUi()
        ThemeManager.applySystemBarIcons(
            this,
            isLightBackground = false,
            isLightNavBar = !ThemeManager.isNightModeActive(this)
        )
    }

    private fun syncThemeAndGlassUi() {
        val mode = ThemeManager.getSavedThemeMode(this)
        applySelectionPillStyle(binding.optThemeDark, selected = mode == AppThemeMode.DARK)
        applySelectionPillStyle(binding.optThemeLight, selected = mode == AppThemeMode.LIGHT)
        applySelectionPillStyle(binding.optThemeSystem, selected = mode == AppThemeMode.SYSTEM)

        val glassEnabled = PreAlertPreferences.isLiquidGlassEnabled(this)
        isSyncingLiquidGlassSwitch = true
        binding.switchLiquidGlass.isChecked = glassEnabled
        isSyncingLiquidGlassSwitch = false

        opticsState = PreAlertPreferences.getLiquidGlassOptics(this)
        syncOpticsUi(opticsState, glassEnabled)

        binding.tvPreviewSub.setText(
            if (glassEnabled) R.string.settings_preview_sample_sub
            else R.string.settings_preview_sample_sub_solid
        )
        if (glassEnabled) {
            binding.previewGlassLens.visibility = View.VISIBLE
            binding.cardSettingsGlassPreview.setBackgroundColor(Color.TRANSPARENT)
            binding.cardSettingsGlassPreview.alpha = 1f
        } else {
            binding.previewGlassLens.visibility = View.GONE
            binding.cardSettingsGlassPreview.setBackgroundResource(R.drawable.bg_alarm_card_luxury_active)
            binding.cardSettingsGlassPreview.alpha = 0.94f
        }
    }

    private fun setupOpticsShaderControls() {
        fun onOpticsUpdated(updated: LiquidGlassOptics) {
            opticsState = updated.clamped()
            PreAlertPreferences.setLiquidGlassOptics(this, opticsState)
            updateOpticsValueLabels(opticsState)
            applyLiveOpticsToPreviewAndDock()
        }

        binding.sliderGlassCornerRadius.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || isSyncingOpticsSliders) return@addOnChangeListener
            onOpticsUpdated(opticsState.copy(cornerRadiusDp = value))
        }
        binding.sliderGlassBlur.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || isSyncingOpticsSliders) return@addOnChangeListener
            onOpticsUpdated(opticsState.copy(blurIntensityDp = value))
        }
        binding.sliderGlassRefraction.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || isSyncingOpticsSliders) return@addOnChangeListener
            onOpticsUpdated(opticsState.copy(refraction = value / 100f))
        }
        binding.sliderGlassSpecularRim.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || isSyncingOpticsSliders) return@addOnChangeListener
            onOpticsUpdated(opticsState.copy(specularRim = value / 100f))
        }
        binding.sliderGlassTintScrim.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || isSyncingOpticsSliders) return@addOnChangeListener
            onOpticsUpdated(opticsState.copy(tintScrim = value / 100f))
        }
        binding.sliderGlassAccentGlow.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || isSyncingOpticsSliders) return@addOnChangeListener
            onOpticsUpdated(opticsState.copy(accentGlow = value / 100f))
        }
        binding.sliderGlassEdgeFalloff.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || isSyncingOpticsSliders) return@addOnChangeListener
            onOpticsUpdated(opticsState.copy(edgeFalloff = value / 100f))
        }
        binding.sliderGlassLensZoom.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || isSyncingOpticsSliders) return@addOnChangeListener
            onOpticsUpdated(opticsState.copy(lensZoom = value / 100f))
        }
        binding.sliderGlassRefractionCurve.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || isSyncingOpticsSliders) return@addOnChangeListener
            onOpticsUpdated(opticsState.copy(refractionCurve = value / 10f))
        }
        binding.sliderGlassDispersion.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || isSyncingOpticsSliders) return@addOnChangeListener
            onOpticsUpdated(opticsState.copy(dispersion = value / 100f))
        }

        binding.btnResetOptics.setOnClickListener {
            opticsState = PreAlertPreferences.resetLiquidGlassOptics(this)
            syncOpticsUi(opticsState, PreAlertPreferences.isLiquidGlassEnabled(this))
            applyLiveOpticsToPreviewAndDock()
            Toast.makeText(this, R.string.optics_reset_toast, Toast.LENGTH_SHORT).show()
        }
    }

    private fun syncOpticsUi(optics: LiquidGlassOptics, glassEnabled: Boolean) {
        isSyncingOpticsSliders = true
        binding.sliderGlassCornerRadius.value =
            optics.cornerRadiusDp.roundToInt().toFloat().coerceIn(8f, 40f)
        binding.sliderGlassBlur.value =
            optics.blurIntensityDp.roundToInt().toFloat().coerceIn(0f, 36f)
        binding.sliderGlassRefraction.value =
            (optics.refraction * 100f).roundToInt().toFloat().coerceIn(0f, 100f)
        binding.sliderGlassSpecularRim.value =
            (optics.specularRim * 100f).roundToInt().toFloat().coerceIn(0f, 100f)
        binding.sliderGlassTintScrim.value =
            (optics.tintScrim * 100f).roundToInt().toFloat().coerceIn(0f, 45f)
        binding.sliderGlassAccentGlow.value =
            (optics.accentGlow * 100f).roundToInt().toFloat().coerceIn(0f, 100f)
        binding.sliderGlassEdgeFalloff.value =
            (optics.edgeFalloff * 100f).roundToInt().toFloat().coerceIn(10f, 60f)
        binding.sliderGlassLensZoom.value =
            (optics.lensZoom * 100f).roundToInt().toFloat().coerceIn(90f, 115f)
        binding.sliderGlassRefractionCurve.value =
            (optics.refractionCurve * 10f).roundToInt().toFloat().coerceIn(10f, 40f)
        binding.sliderGlassDispersion.value =
            (optics.dispersion * 100f).roundToInt().toFloat().coerceIn(0f, 30f)
        isSyncingOpticsSliders = false

        updateOpticsValueLabels(optics)

        val sliders = listOf(
            binding.sliderGlassCornerRadius,
            binding.sliderGlassBlur,
            binding.sliderGlassRefraction,
            binding.sliderGlassSpecularRim,
            binding.sliderGlassTintScrim,
            binding.sliderGlassAccentGlow,
            binding.sliderGlassEdgeFalloff,
            binding.sliderGlassLensZoom,
            binding.sliderGlassRefractionCurve,
            binding.sliderGlassDispersion
        )
        sliders.forEach { it.isEnabled = glassEnabled }
        binding.cardOpticsShaderControls.alpha = if (glassEnabled) 1f else 0.58f
        binding.tvOpticsSubtitle.setText(
            if (glassEnabled) R.string.optics_controls_subtitle
            else R.string.optics_preview_disabled_note
        )
    }

    private fun updateOpticsValueLabels(optics: LiquidGlassOptics) {
        binding.tvValCornerRadius.text = getString(R.string.optics_val_dp, optics.cornerRadiusDp.roundToInt())
        binding.tvValBlurIntensity.text = getString(R.string.optics_val_dp, optics.blurIntensityDp.roundToInt())
        binding.tvValRefraction.text = getString(R.string.optics_val_percent, (optics.refraction * 100f).roundToInt())
        binding.tvValSpecularRim.text = getString(R.string.optics_val_percent, (optics.specularRim * 100f).roundToInt())
        binding.tvValTintScrim.text = getString(R.string.optics_val_percent, (optics.tintScrim * 100f).roundToInt())
        binding.tvValAccentGlow.text = getString(R.string.optics_val_percent, (optics.accentGlow * 100f).roundToInt())
        binding.tvValEdgeFalloff.text = getString(R.string.optics_val_percent, (optics.edgeFalloff * 100f).roundToInt())
        binding.tvValLensZoom.text = getString(R.string.optics_val_zoom, optics.lensZoom)
        binding.tvValRefractionCurve.text = getString(R.string.optics_val_curve, optics.refractionCurve)
        binding.tvValDispersion.text = getString(R.string.optics_val_percent, (optics.dispersion * 100f).roundToInt())
    }

    private fun applyLiveOpticsToPreviewAndDock() {
        val enabled = PreAlertPreferences.isLiquidGlassEnabled(this)
        binding.previewGlassLens.updateLiquidGlassOptics(
            optics = opticsState,
            enabled = enabled,
            useDynamicCornerOutline = true,
            isPureBackdropLens = true
        )
        binding.root.findViewById<BlurView>(R.id.bottomNavDock)?.updateLiquidGlassOptics(
            optics = opticsState,
            enabled = enabled,
            useDynamicCornerOutline = false,
            isPureBackdropLens = false
        )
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
    }

    private fun syncPreAlertUi() {
        val selected = PreAlertPreferences.getPreAlertDistanceMeters(this)
        applySelectionPillStyle(binding.optPreAlertOff, selected == PreAlertPreferences.PRE_ALERT_OFF)
        applySelectionPillStyle(binding.optPreAlert300, selected == PreAlertPreferences.PRE_ALERT_300M)
        applySelectionPillStyle(binding.optPreAlert500, selected == PreAlertPreferences.PRE_ALERT_500M)
        applySelectionPillStyle(binding.optPreAlert1000, selected == PreAlertPreferences.PRE_ALERT_1000M)
    }

    private fun syncEnforcementSwitchesUi() {
        isSyncingEnforcementSwitches = true
        binding.switchForceGpsKeepOn.isChecked = PreAlertPreferences.isForcedGpsKeepOnEnabled(this)
        binding.switchForceSilentOverride.isChecked = PreAlertPreferences.isForceSilentOverrideEnabled(this)
        binding.switchBatterySaver.isChecked = PreAlertPreferences.isBatterySaverEnabled(this)
        isSyncingEnforcementSwitches = false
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
                result.onSuccess { (count, restoredPreAlert) ->
                    if (restoredPreAlert != null) {
                        PreAlertPreferences.setPreAlertDistanceMeters(
                            this@SettingsActivity,
                            restoredPreAlert
                        )
                        syncPreAlertUi()
                    }
                    syncTrackingServiceIfPossible()
                    Toast.makeText(
                        this@SettingsActivity,
                        getString(R.string.backup_import_success, count),
                        Toast.LENGTH_SHORT
                    ).show()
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
            view.setTextColor(ContextCompat.getColor(this, R.color.accent_emerald))
        } else {
            view.setBackgroundResource(R.drawable.bg_luxury_glass_pill)
            view.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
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
        binding.progressPermHealth.max = totalCount
        binding.progressPermHealth.setProgressCompat(grantedCount, true)
        binding.progressPermHealth.setIndicatorColor(
            ContextCompat.getColor(
                this,
                if (missingCount == 0) R.color.accent_emerald else R.color.accent_amber
            )
        )
        binding.tvPermHealthSubtitle.setText(
            if (missingCount == 0) R.string.settings_perm_score_subtitle_ok
            else R.string.settings_perm_score_subtitle_missing
        )

        if (missingCount == 0) {
            binding.tvSettingsPermSummaryBadge.setText(R.string.settings_perm_all_ready)
            binding.tvSettingsPermSummaryBadge.setBackgroundResource(R.drawable.bg_badge_emerald)
            binding.tvSettingsPermSummaryBadge.setTextColor(
                ContextCompat.getColor(this, R.color.accent_emerald)
            )
        } else {
            binding.tvSettingsPermSummaryBadge.text =
                getString(R.string.settings_perm_needed, missingCount)
            binding.tvSettingsPermSummaryBadge.setBackgroundResource(R.drawable.bg_badge_amber)
            binding.tvSettingsPermSummaryBadge.setTextColor(
                ContextCompat.getColor(this, R.color.accent_amber)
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
            button.setTextColor(ContextCompat.getColor(this, R.color.accent_emerald))
            button.isEnabled = false
        } else {
            button.setText(R.string.perm_status_grant)
            button.setBackgroundResource(R.drawable.bg_badge_amber)
            button.setTextColor(ContextCompat.getColor(this, R.color.accent_amber))
            button.isEnabled = true
        }
    }

    private fun selectSettingsTab(activeTab: TextView, animate: Boolean = true) {
        if (animate) {
            TransitionHelper.animateLayoutChange(binding.settingsContentContainer, 180L)
        }
        binding.sectionSettingsAlerts.visibility =
            if (activeTab === binding.tabSettingsAlerts) View.VISIBLE else View.GONE
        binding.cardSettingsPermissions.visibility =
            if (activeTab === binding.tabSettingsPermissions) View.VISIBLE else View.GONE
        binding.sectionSettingsAppearance.visibility =
            if (activeTab === binding.tabSettingsAppearance) View.VISIBLE else View.GONE
        binding.sectionSettingsUpdatesData.visibility =
            if (activeTab === binding.tabSettingsData) View.VISIBLE else View.GONE

        highlightQuickJumpTab(activeTab)
        binding.scrollSettings.post {
            binding.scrollSettings.scrollTo(0, 0)
        }
    }

    private fun highlightQuickJumpTab(activeTab: TextView) {
        currentActiveTab = activeTab
        val tabs = listOf(
            binding.tabSettingsAlerts,
            binding.tabSettingsPermissions,
            binding.tabSettingsAppearance,
            binding.tabSettingsData
        )
        tabs.forEach { tab ->
            val selected = tab === activeTab
            if (selected) {
                tab.setBackgroundResource(R.drawable.bg_white_planner_card)
                tab.setTextColor(ContextCompat.getColor(this, R.color.accent_cyan))
            } else {
                tab.setBackgroundResource(R.drawable.bg_circle_translucent_white)
                tab.setTextColor(ContextCompat.getColor(this, R.color.hero_text_on_violet))
            }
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
            binding.progressUpdateDownload.setProgressCompat(update.downloadPercent, true)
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
        if (!apkUpdateManager.verifyApkSignatureMatchesCurrentApp(apkFile)) {
            Toast.makeText(this, R.string.update_signature_invalid, Toast.LENGTH_LONG).show()
            return
        }
        if (!apkUpdateManager.canRequestPackageInstalls()) {
            pendingInstallApk = apkFile
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.update_btn_install)
                .setMessage(R.string.update_install_perm_msg)
                .setPositiveButton(R.string.perm_open_settings) { _, _ ->
                    installPermissionLauncher.launch(apkUpdateManager.buildInstallPermissionIntent())
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        launchApkInstaller(apkFile)
    }

    private fun launchApkInstaller(apkFile: File) {
        if (!apkUpdateManager.verifyApkSignatureMatchesCurrentApp(apkFile)) {
            Toast.makeText(this, R.string.update_signature_invalid, Toast.LENGTH_LONG).show()
            return
        }
        runCatching {
            startActivity(apkUpdateManager.buildInstallApkIntent(apkFile))
        }.onFailure {
            Toast.makeText(this, R.string.update_check_failed, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val EXTRA_SCROLL_TO_UPDATES = "extra_scroll_to_updates"
    }
}
