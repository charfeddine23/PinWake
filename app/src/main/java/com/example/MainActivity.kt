package com.example

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PointF
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.OvershootInterpolator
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
import androidx.core.widget.ImageViewCompat
import androidx.core.widget.NestedScrollView
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.example.data.local.entity.FavoriteCategory
import com.example.data.local.entity.GeoAlarmEntity
import com.example.databinding.ActivityMainBinding
import com.example.databinding.DialogInstallUpdateBinding
import com.example.databinding.DialogQuickAssignPinBinding
import com.example.service.PinWakeService
import com.example.ui.alarms.AlarmsActivity
import com.example.ui.common.QuickEditAlarmSheet
import com.example.ui.common.SmartRadiusPickerController
import com.example.ui.dashboard.DashboardUiState
import com.example.ui.dashboard.DashboardViewModel
import com.example.ui.dashboard.UpdateUiState
import com.example.ui.history.TripsHistoryActivity
import com.example.ui.map.MapPickerActivity
import com.example.ui.settings.SettingsActivity
import com.example.util.ApkUpdateManager
import com.example.util.AppUpdateInfo
import com.example.util.BottomNavHelper
import com.example.util.BottomNavTab
import com.example.util.DistanceFormatter
import com.example.util.GpsEnforcementHelper
import com.example.util.LanguageManager
import com.example.util.MapLinkParser
import com.example.util.MapStyleHelper
import com.example.util.NavigationAssistCalculator
import com.example.util.NavigationAssistHelper
import com.example.util.OpenFreeMapStyle
import com.example.util.OpenFreeMapStyles
import com.example.util.PermissionHelper
import com.example.util.PreAlertPreferences
import com.example.util.SafeMapLocationEngine
import com.example.util.ThemeManager
import com.example.util.TransitionHelper
import com.example.util.setupLiquidGlass
import com.example.util.updateLiquidGlassState
import eightbitlab.com.blurview.BlurView
import kotlinx.coroutines.launch
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.LocationComponentOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.geojson.FeatureCollection
import java.io.File
import java.util.Locale
import kotlin.math.hypot

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val viewModel: DashboardViewModel by viewModels {
        val container = (application as PinWakeApplication).container
        DashboardViewModel.Factory(container.repository, container.apkUpdateManager)
    }

    private lateinit var sheetBehavior: BottomSheetBehavior<NestedScrollView>
    private var heroMap: MapLibreMap? = null
    private var loadedHeroStyle: OpenFreeMapStyle? = null
    private var loadedHero3dState: Boolean? = null
    private var lastHeroGeofenceKey: String? = null
    private var lastHeroSavedPlacesKey: String? = null
    private var lastHeroCameraKey: String? = null
    private var focusedPlaceLockId: Long? = null
    private var sysTopInset: Int = 0
    private var sysBottomInset: Int = 0
    private var computedHalfSlideOffset: Float = 0.65f
    private var lastSheetState: Int = BottomSheetBehavior.STATE_HALF_EXPANDED
    private var activeSingleFixListener: LocationListener? = null
    private var onDemandNavLocationListener: LocationListener? = null
    private var onDemandNavIntervalMs: Long = -1L
    private var onDemandUserLocation: Location? = null
    private var isResumedForNavAssist: Boolean = false
    private var isHeroRadarActive: Boolean = false
    private var selectedQuickNavCategory: FavoriteCategory? = null
    private var pendingCenterOnLocation: Boolean = false
    private var pendingArmAlarm: GeoAlarmEntity? = null
    private val mapHoldHandler = Handler(Looper.getMainLooper())
    private var pendingMapHoldRunnable: Runnable? = null
    private var quickAssignDialog: BottomSheetDialog? = null
    private var installUpdateDialog: BottomSheetDialog? = null
    private var brandArrowPulseAnimator: ObjectAnimator? = null
    private var heroRadarDotPulseAnimator: ObjectAnimator? = null
    private var pendingInstallApk: File? = null
    private var promptedGpsThisSession = false
    private var isGpsDialogShowing = false
    private var providersReceiverRegistered = false
    private var pendingRingtoneCallback: ((uri: String?, title: String) -> Unit)? = null

    private val ringtonePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = pendingRingtoneCallback
        pendingRingtoneCallback = null
        if (result.resultCode != RESULT_OK || callback == null) return@registerForActivityResult
        val uri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
        }
        val title = if (uri != null) {
            RingtoneManager.getRingtone(this, uri)?.getTitle(this)
                ?: getString(R.string.ringtone_default_alarm)
        } else {
            getString(R.string.ringtone_default_alarm)
        }
        callback(uri?.toString(), title)
    }

    private val providersChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == LocationManager.PROVIDERS_CHANGED_ACTION) {
                val state = viewModel.uiState.value
                renderTelemetryBanner(state)
                renderNavigationAssist(state)
            }
        }
    }

    private val apkUpdateManager: ApkUpdateManager by lazy {
        (application as PinWakeApplication).container.apkUpdateManager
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

    private val restoreSheetBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            sheetBehavior.state = BottomSheetBehavior.STATE_EXPANDED
        }
    }

    private val safeLocationEngine by lazy { SafeMapLocationEngine(this) }

    private val fineLocationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshSettingsAttentionDot()
        val pendingToArm = pendingArmAlarm
        pendingArmAlarm = null
        if (hasFineOrCoarseLocation()) {
            if (pendingToArm != null) {
                viewModel.setAlarmActive(pendingToArm, true) { hasActive ->
                    if (hasActive) {
                        PinWakeService.startOrSync(this)
                        if (GpsEnforcementHelper.isGpsProviderEnabled(this)) {
                            PermissionHelper.promptMandatoryBackgroundReadinessIfNeeded(this)
                        }
                    }
                }
            } else {
                syncTrackingServiceIfPossible()
            }
            heroMap?.style?.let { style ->
                if (style.isFullyLoaded) enableHeroLocationPuck(style, forceReapplyStyle = false)
            }
            if (pendingCenterOnLocation) {
                pendingCenterOnLocation = false
                centerHeroOnCurrentLocation()
            } else {
                lastHeroCameraKey = null
                updateHeroMapViewport(viewModel.uiState.value)
            }
        } else {
            pendingCenterOnLocation = false
            if (pendingToArm != null) {
                Toast.makeText(this, R.string.perm_location_needed_to_arm, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!isRobolectric()) {
            MapLibre.getInstance(this)
        }
        enableEdgeToEdge()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val initialStyle = OpenFreeMapStyles.getSavedStyle(this)
        ThemeManager.applySystemBarIcons(this, !initialStyle.isDark)
        binding.topLiquidGlassBlur.setUseDarkGlass(initialStyle.isDark)

        binding.dashboardMapView.onCreate(savedInstanceState)

        onBackPressedDispatcher.addCallback(this, restoreSheetBackCallback)
        binding.tvTopVersionBadge.text =
            getString(R.string.update_pill_version, BuildConfig.VERSION_NAME)
        setupBottomSheet(savedInstanceState == null)
        applyEdgeToEdgeInsets()
        setupLiquidGlassUi()
        setupBottomNav()
        setupHeroMap()
        setupClicks()
        observeDashboard()

        if (!providersReceiverRegistered) {
            ContextCompat.registerReceiver(
                this,
                providersChangedReceiver,
                IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION),
                ContextCompat.RECEIVER_EXPORTED
            )
            providersReceiverRegistered = true
        }

        if (savedInstanceState == null) {
            handleIncomingShareIntent(intent)
            maybeHandlePromptEnableGpsIntent(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingShareIntent(intent)
        maybeHandlePromptEnableGpsIntent(intent)
    }

    private fun setupBottomSheet(initialExpanded: Boolean) {
        sheetBehavior = BottomSheetBehavior.from(binding.scrollDashboard).apply {
            isFitToContents = true
            isHideable = false
            skipCollapsed = false
            isDraggable = true
            if (initialExpanded) {
                state = BottomSheetBehavior.STATE_EXPANDED
                lastSheetState = BottomSheetBehavior.STATE_EXPANDED
            } else {
                lastSheetState = state
            }
        }

        sheetBehavior.addBottomSheetCallback(object : BottomSheetBehavior.BottomSheetCallback() {
            override fun onStateChanged(bottomSheet: View, newState: Int) {
                if (newState == BottomSheetBehavior.STATE_SETTLING ||
                    newState == BottomSheetBehavior.STATE_DRAGGING
                ) {
                    if (binding.scrollDashboard.layerType != View.LAYER_TYPE_HARDWARE) {
                        binding.scrollDashboard.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                    }
                    return
                }
                if (binding.scrollDashboard.layerType != View.LAYER_TYPE_NONE) {
                    binding.scrollDashboard.setLayerType(View.LAYER_TYPE_NONE, null)
                }
                val previous = lastSheetState
                lastSheetState = newState
                restoreSheetBackCallback.isEnabled = newState == BottomSheetBehavior.STATE_COLLAPSED
                syncModeForSheetState(
                    state = newState,
                    animateCamera = previous != newState
                )
            }

            override fun onSlide(bottomSheet: View, slideOffset: Float) {
                updateChromeForSlideOffset(slideOffset)
            }
        })

        binding.rootCoordinator.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateBottomSheetGeometry()
        }
        binding.heroVioletHeader.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateBottomSheetGeometry()
        }
    }

    override fun onStart() {
        super.onStart()
        binding.dashboardMapView.onStart()
    }

    override fun onResume() {
        super.onResume()
        isResumedForNavAssist = true
        binding.dashboardMapView.onResume()
        setupLiquidGlassUi()
        setupBottomNav()
        refreshSettingsAttentionDot()
        syncTrackingServiceIfPossible()
        renderTelemetryBanner(viewModel.uiState.value)
        renderNavigationAssist(viewModel.uiState.value)
        checkGpsOnResume()

        val savedStyle = OpenFreeMapStyles.getSavedStyle(this)
        val saved3d = OpenFreeMapStyles.is3dBuildingsEnabled(this)
        ThemeManager.applySystemBarIcons(this, !savedStyle.isDark)
        binding.topLiquidGlassBlur.setUseDarkGlass(savedStyle.isDark)

        val map = heroMap
        val currentStyle = map?.style
        if (map != null && currentStyle != null && currentStyle.isFullyLoaded) {
            when {
                loadedHeroStyle != savedStyle -> applyHeroMapStyle(savedStyle)
                loadedHero3dState != saved3d -> {
                    loadedHero3dState = saved3d
                    MapStyleHelper.applyGoogleNavigationStyling(
                        style = currentStyle,
                        mode = savedStyle,
                        enable3dBuildings = saved3d
                    )
                    updateHeroMapViewport(viewModel.uiState.value, forceRefresh = true)
                }
                else -> updateHeroMapViewport(viewModel.uiState.value)
            }
        } else {
            updateHeroMapViewport(viewModel.uiState.value)
        }
    }

    private fun setupLiquidGlassUi() {
        binding.pillBrandHeader.setupLiquidGlass(
            blurTarget = binding.blurTargetMain,
            glassBackgroundRes = R.drawable.glass_pill,
            fallbackBackgroundRes = R.drawable.glass_pill_fallback
        )
        binding.btnSettings.setupLiquidGlass(
            blurTarget = binding.blurTargetMain,
            glassBackgroundRes = R.drawable.glass_circle,
            fallbackBackgroundRes = R.drawable.glass_circle_fallback
        )
        binding.pillLiveRadar.setupLiquidGlass(
            blurTarget = binding.blurTargetMain,
            glassBackgroundRes = R.drawable.glass_pill,
            fallbackBackgroundRes = R.drawable.glass_pill_fallback
        )
        binding.btnMyLocationFullMap.setupLiquidGlass(
            blurTarget = binding.blurTargetMain,
            glassBackgroundRes = R.drawable.bg_circle_indigo_fab,
            fallbackBackgroundRes = R.drawable.bg_circle_indigo_fab
        )
        binding.btnQuickWorkFullMap.setupLiquidGlass(
            blurTarget = binding.blurTargetMain,
            glassBackgroundRes = R.drawable.glass_pill,
            fallbackBackgroundRes = R.drawable.glass_pill_fallback
        )
        binding.btnQuickHomeFullMap.setupLiquidGlass(
            blurTarget = binding.blurTargetMain,
            glassBackgroundRes = R.drawable.glass_pill,
            fallbackBackgroundRes = R.drawable.glass_pill_fallback
        )
        binding.blurDashboardSheet.setupLiquidGlass(
            blurTarget = binding.blurTargetMain,
            glassBackgroundRes = R.drawable.glass_sheet,
            fallbackBackgroundRes = R.drawable.glass_sheet_fallback
        )
        renderFullMapQuickDockStates(viewModel.uiState.value)
        renderBrandUpdateIndicator(viewModel.updateState.value)
    }

    private fun setupBottomNav() {
        BottomNavHelper.bind(
            activity = this,
            rootView = binding.root,
            blurTarget = binding.blurTargetMain,
            activeTab = BottomNavTab.HOME,
            onPinNewClick = { openMapPicker() },
            onHomeReclicked = {
                sheetBehavior.state = BottomSheetBehavior.STATE_EXPANDED
            }
        )
    }

    override fun onPause() {
        isResumedForNavAssist = false
        stopOnDemandNavAssistUpdates()
        cancelPendingMapHold()
        binding.dashboardMapView.onPause()
        super.onPause()
    }

    override fun onStop() {
        binding.dashboardMapView.onStop()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        binding.dashboardMapView.onSaveInstanceState(outState)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        binding.dashboardMapView.onLowMemory()
    }

    override fun onDestroy() {
        isResumedForNavAssist = false
        stopOnDemandNavAssistUpdates()
        cancelPendingMapHold()
        stopBrandArrowPulse()
        stopTelemetryDotPulse()
        quickAssignDialog?.dismiss()
        quickAssignDialog = null
        installUpdateDialog?.dismiss()
        installUpdateDialog = null
        activeSingleFixListener?.let { listener ->
            runCatching { getSystemService(LocationManager::class.java)?.removeUpdates(listener) }
        }
        activeSingleFixListener = null
        disableLocationComponentSafely()
        if (providersReceiverRegistered) {
            runCatching { unregisterReceiver(providersChangedReceiver) }
            providersReceiverRegistered = false
        }
        binding.dashboardMapView.onDestroy()
        super.onDestroy()
    }

    @SuppressLint("MissingPermission")
    private fun disableLocationComponentSafely() {
        if (!PermissionHelper.hasTrackingLocation(this)) return
        runCatching {
            heroMap?.locationComponent?.takeIf { it.isLocationComponentActivated }?.isLocationComponentEnabled = false
        }
    }

    private fun applyEdgeToEdgeInsets() {
        val density = resources.displayMetrics.density
        val baseTopPad = binding.topFloatingBar.paddingTop
        val baseHeroTopPad = (66f * density).toInt()
        val baseSheetContentBottom = binding.contentContainer.paddingBottom
        val baseDockBottomMargin = (14f * density).toInt()

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootCoordinator) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            sysTopInset = sysBars.top
            sysBottomInset = sysBars.bottom

            val targetTopPad = baseTopPad + sysBars.top
            if (binding.topFloatingBar.paddingTop != targetTopPad) {
                binding.topFloatingBar.updatePadding(top = targetTopPad)
            }

            val targetHeroTopPad = baseHeroTopPad + sysBars.top
            if (binding.heroVioletHeader.paddingTop != targetHeroTopPad) {
                binding.heroVioletHeader.updatePadding(top = targetHeroTopPad)
            }

            val targetContentBottom = baseSheetContentBottom + sysBars.bottom
            if (binding.contentContainer.paddingBottom != targetContentBottom) {
                binding.contentContainer.updatePadding(bottom = targetContentBottom)
            }

            binding.root.findViewById<View>(R.id.bottomNavDock)?.let { dock ->
                val dockLp = dock.layoutParams as? android.view.ViewGroup.MarginLayoutParams
                val targetDockBottom = baseDockBottomMargin + sysBars.bottom
                if (dockLp != null && dockLp.bottomMargin != targetDockBottom) {
                    dockLp.bottomMargin = targetDockBottom
                    dock.layoutParams = dockLp
                }
            }

            val targetBlurHeight = (94f * density).toInt() + sysBars.top
            val blurParams = binding.topLiquidGlassBlur.layoutParams
            if (blurParams.height != targetBlurHeight) {
                blurParams.height = targetBlurHeight
                binding.topLiquidGlassBlur.layoutParams = blurParams
            }
            binding.topLiquidGlassBlur.pivotY = 0f

            updateBottomSheetGeometry()
            insets
        }
    }

    private fun updateBottomSheetGeometry() {
        val parentHeight = binding.rootCoordinator.height
        if (parentHeight <= 0) return

        val density = resources.displayMetrics.density
        val measuredHeroHeight = binding.heroVioletHeader.height
        val expandedOffsetPx = if (measuredHeroHeight > 0) {
            (measuredHeroHeight + (14f * density).toInt()).coerceAtLeast((180f * density).toInt() + sysTopInset)
        } else {
            (256f * density).toInt() + sysTopInset
        }

        val handleHeight = if (binding.layoutSheetHandle.height > 0) {
            binding.layoutSheetHandle.height
        } else {
            (28f * density).toInt()
        }
        val whereToHeight = if (binding.btnWhereTo.height > 0) {
            binding.btnWhereTo.height
        } else {
            (62f * density).toInt()
        }
        val topPadPx = binding.contentContainer.paddingTop
        val dockClearancePx = (90f * density).toInt() + sysBottomInset
        val targetPeekHeight = (topPadPx + handleHeight + whereToHeight + dockClearancePx)
            .coerceAtMost((parentHeight * 0.48f).toInt())

        if (sheetBehavior.peekHeight != targetPeekHeight) {
            sheetBehavior.peekHeight = targetPeekHeight
        }
        val targetMaxHeight = (parentHeight - expandedOffsetPx).coerceAtLeast(targetPeekHeight)
        if (sheetBehavior.maxHeight != targetMaxHeight) {
            sheetBehavior.maxHeight = targetMaxHeight
        }
        val scrollParams = binding.scrollDashboard.layoutParams
        if (scrollParams.height != android.view.ViewGroup.LayoutParams.WRAP_CONTENT) {
            scrollParams.height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            binding.scrollDashboard.layoutParams = scrollParams
        }

        computedHalfSlideOffset = 1f

        val stackParams = binding.stackQuickFavMapButtons.layoutParams as
            androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams
        val targetStackBottom = targetPeekHeight + (14f * density).toInt()
        if (stackParams.bottomMargin != targetStackBottom) {
            stackParams.bottomMargin = targetStackBottom
            binding.stackQuickFavMapButtons.layoutParams = stackParams
        }

        val currentSlide = when (sheetBehavior.state) {
            BottomSheetBehavior.STATE_COLLAPSED -> 0f
            else -> 1f
        }
        updateChromeForSlideOffset(currentSlide)
    }

    private fun updateChromeForSlideOffset(slideOffset: Float) {
        val collapseFactor = slideOffset.coerceIn(0f, 1f)
        val density = resources.displayMetrics.density

        val bodyAlpha = ((collapseFactor - 0.12f) / 0.48f).coerceIn(0f, 1f)
        binding.sheetBodyContainer.alpha = bodyAlpha
        val bodyVis = if (bodyAlpha <= 0.01f) View.INVISIBLE else View.VISIBLE
        if (binding.sheetBodyContainer.visibility != bodyVis) {
            binding.sheetBodyContainer.visibility = bodyVis
        }

        val heroAlpha = ((collapseFactor - 0.10f) / 0.55f).coerceIn(0f, 1f)
        binding.heroVioletHeader.alpha = heroAlpha
        binding.heroVioletHeader.translationY = -(1f - heroAlpha) * (36f * density)
        val heroVis = if (heroAlpha <= 0.01f) View.INVISIBLE else View.VISIBLE
        if (binding.heroVioletHeader.visibility != heroVis) {
            binding.heroVioletHeader.visibility = heroVis
        }

        // Top command bar stays visible in all modes; top blur fade activates in Full Map Mode
        if (binding.topFloatingBar.visibility != View.VISIBLE) {
            binding.topFloatingBar.visibility = View.VISIBLE
        }
        binding.topFloatingBar.alpha = 1f
        binding.topFloatingBar.translationY = 0f
        binding.topLiquidGlassBlur.alpha = 1f - heroAlpha
        binding.topLiquidGlassBlur.scaleY = 1f
        binding.mapScrimBottom.alpha = collapseFactor

        val measuredSheetTop = binding.scrollDashboard.top
        val sheetTop = if (measuredSheetTop > 0) {
            measuredSheetTop.toFloat()
        } else {
            (260f * density) + sysTopInset
        }
        val pillH = if (binding.pillLiveRadar.height > 0) {
            binding.pillLiveRadar.height.toFloat()
        } else {
            (28f * density)
        }
        val gap = 12f * density
        val barBottom = binding.topFloatingBar.bottom.toFloat()
            .coerceAtLeast(sysTopInset + 68f * density)
        val minRadarTop = barBottom + 10f * density
        val halfRadarY = (sheetTop - pillH - gap).coerceAtLeast(minRadarTop)
        binding.pillLiveRadar.translationY =
            minRadarTop + (halfRadarY - minRadarTop) * collapseFactor

        val hasRoomAboveSheet = heroAlpha < 0.35f && sheetTop >= minRadarTop + pillH * 0.4f
        val showRadarPill = isHeroRadarActive && hasRoomAboveSheet
        binding.pillLiveRadar.alpha = if (showRadarPill) (1f - heroAlpha).coerceIn(0f, 1f) else 0f
        val pillVis = if (showRadarPill) View.VISIBLE else View.INVISIBLE
        if (binding.pillLiveRadar.visibility != pillVis) {
            binding.pillLiveRadar.visibility = pillVis
        }

        // Dynamic staggered slide-in for the Full Map quick dock (My Location -> Work -> Home)
        val fullMapQuickAlpha = ((0.42f - collapseFactor) / 0.42f).coerceIn(0f, 1f)
        val dockInteractive = fullMapQuickAlpha > 0.02f
        val dockVis = if (dockInteractive) View.VISIBLE else View.INVISIBLE
        if (binding.stackQuickFavMapButtons.visibility != dockVis) {
            binding.stackQuickFavMapButtons.visibility = dockVis
        }
        binding.stackQuickFavMapButtons.alpha = if (dockInteractive) 1f else 0f

        val tHome = ((fullMapQuickAlpha - 0.00f) / 0.72f).coerceIn(0f, 1f)
        val tWork = ((fullMapQuickAlpha - 0.14f) / 0.72f).coerceIn(0f, 1f)
        val tLoc = ((fullMapQuickAlpha - 0.28f) / 0.72f).coerceIn(0f, 1f)

        applyStaggeredDockItem(binding.btnQuickHomeFullMap, tHome, 16f * density, dockInteractive)
        applyStaggeredDockItem(binding.btnQuickWorkFullMap, tWork, 22f * density, dockInteractive)
        applyStaggeredDockItem(binding.btnMyLocationFullMap, tLoc, 28f * density, dockInteractive)
    }

    private fun applyStaggeredDockItem(
        view: View,
        progress: Float,
        offsetPx: Float,
        interactive: Boolean
    ) {
        val scale = 0.86f + 0.14f * progress
        view.alpha = progress
        view.scaleX = scale
        view.scaleY = scale
        view.translationY = (1f - progress) * offsetPx
        if (view.isClickable != interactive) {
            view.isClickable = interactive
            view.isFocusable = interactive
        }
    }

    private fun syncModeForSheetState(state: Int, animateCamera: Boolean) {
        val isFullMap = state == BottomSheetBehavior.STATE_COLLAPSED
        if (isFullMap) {
            binding.scrollDashboard.scrollTo(0, 0)
            binding.btnMapHeroTap.visibility = View.GONE
            setHeroMapGesturesEnabled(true)
        } else {
            focusedPlaceLockId = null
            cancelPendingMapHold()
            binding.btnMapHeroTap.visibility = View.VISIBLE
            setHeroMapGesturesEnabled(false)
        }

        if (animateCamera) {
            lastHeroCameraKey = null
            updateHeroMapViewport(viewModel.uiState.value, animate = true)
        }
        renderNavigationAssist(viewModel.uiState.value)
    }

    private fun enterFullMapMode() {
        binding.scrollDashboard.scrollTo(0, 0)
        sheetBehavior.state = BottomSheetBehavior.STATE_COLLAPSED
    }

    private fun setHeroMapGesturesEnabled(enabled: Boolean) {
        val map = heroMap ?: return
        map.uiSettings.apply {
            if (enabled) {
                isScrollGesturesEnabled = true
                isZoomGesturesEnabled = true
                isDoubleTapGesturesEnabled = true
                isQuickZoomGesturesEnabled = true
                isTiltGesturesEnabled = true
                isRotateGesturesEnabled = true
                isScaleVelocityAnimationEnabled = true
                isFlingVelocityAnimationEnabled = true
                isRotateVelocityAnimationEnabled = true
            } else {
                setAllGesturesEnabled(false)
            }
        }
    }

    private fun setupHeroMap() {
        if (isRobolectric()) return
        binding.dashboardMapView.getMapAsync { map ->
            if (isDestroyed || isFinishing) return@getMapAsync
            heroMap = map
            MapStyleHelper.configureHighPrecisionMap(
                context = this,
                mapView = binding.dashboardMapView,
                map = map,
                allowGestures = sheetBehavior.state == BottomSheetBehavior.STATE_COLLAPSED
            )
            map.addOnMapClickListener { point ->
                if (sheetBehavior.state != BottomSheetBehavior.STATE_COLLAPSED) {
                    return@addOnMapClickListener false
                }
                val screenPt = map.projection.toScreenLocation(point)
                val features = map.queryRenderedFeatures(
                    screenPt,
                    HERO_SAVED_PLACES_SYMBOL_ID,
                    HERO_SAVED_PLACES_HALO_ID,
                    "$HERO_SAVED_PLACES_SYMBOL_ID-labels"
                )
                val clickedId = features.firstOrNull()?.getNumberProperty("alarmId")?.toLong()
                if (clickedId != null && clickedId > 0L) {
                    openMapPicker(alarmId = clickedId)
                    true
                } else {
                    false
                }
            }
            applyHeroMapStyle(OpenFreeMapStyles.getSavedStyle(this))
        }
    }

    private fun applyHeroMapStyle(styleOption: OpenFreeMapStyle) {
        val map = heroMap ?: return
        val enable3d = OpenFreeMapStyles.is3dBuildingsEnabled(this)
        loadedHeroStyle = styleOption
        loadedHero3dState = enable3d
        binding.topLiquidGlassBlur.setUseDarkGlass(styleOption.isDark)
        ThemeManager.applySystemBarIcons(this, !styleOption.isDark)

        map.setStyle(Style.Builder().fromUri(styleOption.styleUrl)) { loadedStyle ->
            if (isDestroyed || isFinishing) return@setStyle
            MapStyleHelper.applyGoogleNavigationStyling(
                style = loadedStyle,
                mode = styleOption,
                enable3dBuildings = enable3d
            )
            enableHeroLocationPuck(loadedStyle, forceReapplyStyle = true)
            updateHeroMapViewport(viewModel.uiState.value, forceRefresh = true)
            renderNavigationAssist(viewModel.uiState.value)
        }
    }

    @SuppressLint("MissingPermission")
    private fun enableHeroLocationPuck(style: Style, forceReapplyStyle: Boolean = false) {
        if (!hasFineOrCoarseLocation()) return
        val map = heroMap ?: return
        runCatching {
            val locationComponent = map.locationComponent
            if (!forceReapplyStyle &&
                locationComponent.isLocationComponentActivated &&
                locationComponent.isLocationComponentEnabled
            ) {
                return@runCatching
            }
            val isDark = OpenFreeMapStyles.getSavedStyle(this).isDark
            val puckAccent = if (isDark) {
                ContextCompat.getColor(this, R.color.accent_cyan)
            } else {
                Color.parseColor("#256BFF")
            }
            val options = LocationComponentOptions.builder(this)
                .pulseEnabled(true)
                .pulseColor(puckAccent)
                .foregroundTintColor(puckAccent)
                .accuracyColor(ContextCompat.getColor(this, R.color.geofence_fill))
                .build()

            val activation = LocationComponentActivationOptions.builder(this, style)
                .locationComponentOptions(options)
                .useDefaultLocationEngine(false)
                .locationEngine(safeLocationEngine)
                .build()

            locationComponent.apply {
                activateLocationComponent(activation)
                isLocationComponentEnabled = true
                cameraMode = CameraMode.NONE
                renderMode = RenderMode.NORMAL
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun updateHeroMapViewport(
        state: DashboardUiState,
        forceRefresh: Boolean = false,
        animate: Boolean = false
    ) {
        val map = heroMap ?: return
        val style = map.style
        val activeAlarms = state.alarms.filter { it.isActive }
        val pinnedPlaces = state.alarms

        val geoKey = activeAlarms.joinToString("|") {
            "${it.id}:${it.latitude}:${it.longitude}:${it.radiusMeters}"
        }
        val favKey = pinnedPlaces.joinToString("|") {
            "${it.id}:${it.favoriteCategory}:${it.isActive}:${it.title}:${it.latitude}:${it.longitude}"
        }
        val isDark = OpenFreeMapStyles.getSavedStyle(this).isDark

        if (style != null && style.isFullyLoaded) {
            if (forceRefresh || geoKey != lastHeroGeofenceKey) {
                lastHeroGeofenceKey = geoKey
                val features = activeAlarms.map { alarm ->
                    MapStyleHelper.createGeodesicCircleFeature(
                        lat = alarm.latitude,
                        lon = alarm.longitude,
                        radiusMeters = alarm.radiusMeters,
                        steps = 56
                    )
                }
                MapStyleHelper.ensureGeofenceCircleLayers(
                    style = style,
                    sourceId = HERO_GEOFENCE_SOURCE_ID,
                    fillLayerId = HERO_GEOFENCE_FILL_ID,
                    lineLayerId = HERO_GEOFENCE_LINE_ID,
                    features = FeatureCollection.fromFeatures(features),
                    isDark = isDark
                )
            }

            if (forceRefresh || favKey != lastHeroSavedPlacesKey) {
                lastHeroSavedPlacesKey = favKey
                MapStyleHelper.ensureSavedPlaceMarkersLayer(
                    context = this,
                    style = style,
                    sourceId = HERO_SAVED_PLACES_SOURCE_ID,
                    haloLayerId = HERO_SAVED_PLACES_HALO_ID,
                    symbolLayerId = HERO_SAVED_PLACES_SYMBOL_ID,
                    favorites = pinnedPlaces,
                    isDark = isDark
                )
            }
        }

        val isFullMap = sheetBehavior.state == BottomSheetBehavior.STATE_COLLAPSED
        val lockedPlace = if (isFullMap && focusedPlaceLockId != null) {
            state.alarms.firstOrNull { it.id == focusedPlaceLockId }
        } else {
            null
        }
        val targetAlarm = lockedPlace
            ?: activeAlarms.minByOrNull { it.lastDistanceMeters ?: Float.MAX_VALUE }
            ?: state.alarms.firstOrNull()

        if (targetAlarm != null) {
            val modeTag = if (isFullMap) "full" else "hero"
            val camKey = "alarm:$modeTag:${targetAlarm.id}:${targetAlarm.latitude}:${targetAlarm.longitude}"
            if (forceRefresh || camKey != lastHeroCameraKey) {
                lastHeroCameraKey = camKey
                moveHeroCameraWithSheetPadding(
                    map = map,
                    lat = targetAlarm.latitude,
                    lon = targetAlarm.longitude,
                    zoom = if (lockedPlace != null) 16.0 else if (modeTag == "full") 14.5 else 14.5,
                    animate = animate
                )
            }
            return
        }

        if (hasFineOrCoarseLocation()) {
            val best = GpsEnforcementHelper.getBestLocation(this)
            if (best != null) {
                val modeTag = if (isFullMap) "full" else "hero"
                val camKey = "loc:$modeTag:${best.latitude}:${best.longitude}"
                if (forceRefresh || camKey != lastHeroCameraKey) {
                    lastHeroCameraKey = camKey
                    moveHeroCameraWithSheetPadding(
                        map = map,
                        lat = best.latitude,
                        lon = best.longitude,
                        zoom = 14.8,
                        animate = animate
                    )
                }
                return
            }
        }

        if (forceRefresh || lastHeroCameraKey == null) {
            lastHeroCameraKey = "default"
            moveHeroCameraWithSheetPadding(
                map = map,
                lat = 36.77274,
                lon = 3.05884,
                zoom = 12.5,
                animate = animate
            )
        }
    }

    private fun moveHeroCameraWithSheetPadding(
        map: MapLibreMap,
        lat: Double,
        lon: Double,
        zoom: Double,
        animate: Boolean
    ) {
        val density = resources.displayMetrics.density
        val parentHeight = binding.rootCoordinator.height
        val isFullMap = sheetBehavior.state == BottomSheetBehavior.STATE_COLLAPSED
        val topPad = sysTopInset.toDouble() + (56f * density)
        val visibleSheetTop = binding.scrollDashboard.top
        val bottomPad = when {
            parentHeight <= 0 -> 0.0
            isFullMap -> sheetBehavior.peekHeight.toDouble()
            visibleSheetTop in 1 until parentHeight ->
                (parentHeight - visibleSheetTop).coerceAtLeast(0).toDouble()
            else -> {
                val visibleHero = (260f * density) + sysTopInset
                (parentHeight - visibleHero).coerceAtLeast(0f).toDouble()
            }
        }
        val tilt = if (OpenFreeMapStyles.is3dBuildingsEnabled(this)) 24.0 else 0.0
        val pos = CameraPosition.Builder()
            .target(LatLng(lat, lon))
            .zoom(zoom)
            .tilt(tilt)
            .padding(0.0, topPad, 0.0, bottomPad)
            .build()
        val update = CameraUpdateFactory.newCameraPosition(pos)
        if (animate) {
            map.animateCamera(update, 650)
        } else {
            map.moveCamera(update)
        }
    }

    private fun setupClicks() {
        binding.cardHeroFromLocation.setOnClickListener {
            enterFullMapMode()
            if (hasFineOrCoarseLocation()) {
                centerHeroOnCurrentLocation(silentIfUnavailable = false)
            } else {
                pendingCenterOnLocation = true
                requestFineLocation()
            }
        }
        binding.btnHeroQuickPin.setOnClickListener { openMapPicker() }
        binding.btnHeroShowMap.setOnClickListener { enterFullMapMode() }
        binding.btnCarouselViewAll.setOnClickListener {
            TransitionHelper.startActivitySmooth(this, Intent(this, AlarmsActivity::class.java))
        }
        binding.cardCarouselAlarms.setOnClickListener {
            TransitionHelper.startActivitySmooth(this, Intent(this, AlarmsActivity::class.java))
        }
        binding.cardPinNewAlarm.setOnClickListener { openMapPicker() }
        binding.btnWhereTo.setOnClickListener { openMapPicker() }
        binding.btnOpenAlarms.setOnClickListener {
            TransitionHelper.startActivitySmooth(this, Intent(this, AlarmsActivity::class.java))
        }
        binding.btnOpenHistory.setOnClickListener {
            TransitionHelper.startActivitySmooth(this, Intent(this, TripsHistoryActivity::class.java))
        }
        setupMapHeroPullGesture()
        attachMapOneSecondHoldDetector()

        listOf(
            binding.cardHeroFromLocation,
            binding.btnHeroQuickPin,
            binding.btnHeroShowMap,
            binding.btnCarouselViewAll,
            binding.cardCarouselAlarms,
            binding.btnWhereTo,
            binding.cardPinNewAlarm,
            binding.btnOpenAlarms,
            binding.btnOpenHistory,
            binding.btnMyLocationFullMap,
            binding.btnQuickWorkFullMap,
            binding.btnQuickHomeFullMap,
            binding.btnSettings,
            binding.pillBrandHeader,
            binding.btnWhereToNavigate,
            binding.btnClearQuickNav
        ).forEach { attachLuxuryPressFeedback(it) }

        binding.btnClearQuickNav.setOnClickListener {
            selectedQuickNavCategory = null
            focusedPlaceLockId = null
            val currentState = viewModel.uiState.value
            renderFullMapQuickDockStates(currentState)
            renderNavigationAssist(currentState)
        }

        binding.layoutSheetHandle.setOnClickListener {
            if (sheetBehavior.state == BottomSheetBehavior.STATE_COLLAPSED) {
                sheetBehavior.state = BottomSheetBehavior.STATE_EXPANDED
            } else {
                enterFullMapMode()
            }
        }

        binding.btnSettings.setOnClickListener {
            openSettings()
        }

        binding.cardGpsDisabledBanner.setOnClickListener {
            runCatching { startActivity(GpsEnforcementHelper.buildLocationSettingsIntent()) }
        }
        binding.btnEnableGpsBanner.setOnClickListener {
            runCatching { startActivity(GpsEnforcementHelper.buildLocationSettingsIntent()) }
        }

        binding.btnMyLocationFullMap.setOnClickListener {
            selectedQuickNavCategory = null
            focusedPlaceLockId = null
            val currentState = viewModel.uiState.value
            renderFullMapQuickDockStates(currentState)
            renderNavigationAssist(currentState)
            if (hasFineOrCoarseLocation()) {
                if (!GpsEnforcementHelper.isGpsProviderEnabled(this)) {
                    showGpsEnablePromptIfNeeded(mandatory = false)
                    centerHeroOnCurrentLocation(silentIfUnavailable = true)
                } else {
                    centerHeroOnCurrentLocation(silentIfUnavailable = false)
                }
            } else {
                pendingCenterOnLocation = true
                requestFineLocation()
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachLuxuryPressFeedback(view: View) {
        view.setOnTouchListener { target, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    target.animate().cancel()
                    target.animate()
                        .scaleX(0.95f)
                        .scaleY(0.95f)
                        .setDuration(85L)
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    target.animate().cancel()
                    target.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(180L)
                        .setInterpolator(OvershootInterpolator(1.6f))
                        .start()
                }
            }
            false
        }
    }

    private fun cancelPendingMapHold() {
        pendingMapHoldRunnable?.let { mapHoldHandler.removeCallbacks(it) }
        pendingMapHoldRunnable = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachMapOneSecondHoldDetector() {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var holdArmed = false

        binding.dashboardMapView.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelPendingMapHold()
                    val canArm = sheetBehavior.state == BottomSheetBehavior.STATE_COLLAPSED &&
                        event.pointerCount == 1 &&
                        heroMap != null &&
                        quickAssignDialog?.isShowing != true
                    if (canArm) {
                        downX = event.x
                        downY = event.y
                        holdArmed = true
                        val runnable = Runnable {
                            holdArmed = false
                            pendingMapHoldRunnable = null
                            if (isDestroyed || isFinishing) return@Runnable
                            if (sheetBehavior.state != BottomSheetBehavior.STATE_COLLAPSED) return@Runnable
                            val map = heroMap ?: return@Runnable
                            val latLng = map.projection.fromScreenLocation(PointF(downX, downY))
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            val targetZoom = maxOf(map.cameraPosition.zoom, 15.5)
                            moveHeroCameraWithSheetPadding(
                                map = map,
                                lat = latLng.latitude,
                                lon = latLng.longitude,
                                zoom = targetZoom,
                                animate = true
                            )
                            showQuickAssignDialog(latLng.latitude, latLng.longitude)
                        }
                        pendingMapHoldRunnable = runnable
                        mapHoldHandler.postDelayed(runnable, MAP_HOLD_DURATION_MS)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (holdArmed) {
                        val moved = hypot((event.x - downX).toDouble(), (event.y - downY).toDouble())
                        if (event.pointerCount > 1 || moved > touchSlop) {
                            holdArmed = false
                            cancelPendingMapHold()
                        }
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN,
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    holdArmed = false
                    cancelPendingMapHold()
                }
            }
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun centerHeroOnCurrentLocation(silentIfUnavailable: Boolean = false) {
        if (!hasFineOrCoarseLocation()) return
        val map = heroMap ?: return
        val lm = getSystemService(LocationManager::class.java) ?: return

        map.style?.let { style ->
            if (style.isFullyLoaded) enableHeroLocationPuck(style)
        }

        val best = GpsEnforcementHelper.getBestLocation(this)

        if (best != null) {
            runCatching {
                map.locationComponent.takeIf { it.isLocationComponentActivated }?.forceLocationUpdate(best)
            }
            lastHeroCameraKey = "myloc:${best.latitude}:${best.longitude}"
            moveHeroCameraWithSheetPadding(
                map = map,
                lat = best.latitude,
                lon = best.longitude,
                zoom = 16.0,
                animate = true
            )
            return
        }

        val enabledProviders = buildList {
            if (runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)) {
                add(LocationManager.GPS_PROVIDER)
            }
            if (runCatching { lm.isProviderEnabled(LocationManager.PASSIVE_PROVIDER) }.getOrDefault(false)) {
                add(LocationManager.PASSIVE_PROVIDER)
            }
            if (runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)) {
                add(LocationManager.NETWORK_PROVIDER)
            }
        }

        if (enabledProviders.isEmpty()) {
            if (!silentIfUnavailable) {
                showGpsEnablePromptIfNeeded(mandatory = false)
            }
            return
        }

        if (!silentIfUnavailable && GpsEnforcementHelper.isOffline(this)) {
            Toast.makeText(this, R.string.offline_gps_waiting_satellite, Toast.LENGTH_SHORT).show()
        }

        activeSingleFixListener?.let { old ->
            runCatching { lm.removeUpdates(old) }
        }

        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                runCatching { lm.removeUpdates(this) }
                activeSingleFixListener = null
                if (!isDestroyed && !isFinishing) {
                    runCatching {
                        map.locationComponent.takeIf { it.isLocationComponentActivated }
                            ?.forceLocationUpdate(location)
                    }
                    lastHeroCameraKey = "myloc:${location.latitude}:${location.longitude}"
                    moveHeroCameraWithSheetPadding(
                        map = map,
                        lat = location.latitude,
                        lon = location.longitude,
                        zoom = 16.0,
                        animate = true
                    )
                }
            }

            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        activeSingleFixListener = listener

        enabledProviders.forEach { providerName ->
            runCatching {
                lm.requestLocationUpdates(providerName, 0L, 0f, listener, Looper.getMainLooper())
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupMapHeroPullGesture() {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var pulledDown = false

        binding.btnMapHeroTap.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    pulledDown = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!pulledDown) {
                        val dx = event.rawX - downX
                        val dy = event.rawY - downY
                        if (dy > touchSlop && kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.1f) {
                            pulledDown = true
                            enterFullMapMode()
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!pulledDown) {
                        val dx = kotlin.math.abs(event.rawX - downX)
                        val dy = kotlin.math.abs(event.rawY - downY)
                        if (dx <= touchSlop && dy <= touchSlop) {
                            view.performClick()
                            openMapPicker()
                        }
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    pulledDown = false
                    true
                }
                else -> false
            }
        }
    }

    private fun observeDashboard() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.uiState.collect { state ->
                        renderState(state)
                    }
                }
                launch {
                    viewModel.updateState.collect { update ->
                        renderBrandUpdateIndicator(update)
                        refreshSettingsAttentionDot()
                    }
                }
            }
        }
    }

    private fun renderState(state: DashboardUiState) {
        binding.tvAlarmsButtonSubtitle.text = if (state.alarms.isEmpty()) {
            getString(R.string.alarms_button_subtitle_empty)
        } else {
            getString(R.string.alarms_button_subtitle_count, state.alarms.size)
        }
        binding.tvActiveAlarmCount.text = getString(R.string.status_active_count, state.activeCount)
        if (state.activeCount > 0) {
            binding.tvActiveAlarmCount.setBackgroundResource(R.drawable.bg_badge_emerald)
            binding.tvActiveAlarmCount.setTextColor(
                ContextCompat.getColor(this, R.color.accent_emerald)
            )
        } else {
            binding.tvActiveAlarmCount.setBackgroundResource(R.drawable.bg_liquid_glass_pill)
            binding.tvActiveAlarmCount.setTextColor(
                ContextCompat.getColor(this, R.color.text_secondary)
            )
        }

        val tripCount = state.recentTrips.size
        binding.tvHistoryButtonSubtitle.text = if (tripCount == 0) {
            getString(R.string.history_button_subtitle_empty)
        } else {
            getString(R.string.history_button_subtitle_count, tripCount)
        }
        binding.tvHistoryCountBadge.text = tripCount.toString()
        if (tripCount > 0) {
            binding.tvHistoryCountBadge.setBackgroundResource(R.drawable.bg_badge_cyan)
            binding.tvHistoryCountBadge.setTextColor(
                ContextCompat.getColor(this, R.color.accent_cyan_glow)
            )
        } else {
            binding.tvHistoryCountBadge.setBackgroundResource(R.drawable.bg_liquid_glass_pill)
            binding.tvHistoryCountBadge.setTextColor(
                ContextCompat.getColor(this, R.color.text_secondary)
            )
        }

        binding.tvCarouselAlarmsMetric.text = getString(R.string.carousel_card_all_sub, state.alarms.size)
        renderTelemetryBanner(state)
        updateHeroMapViewport(state)
        renderNavigationAssist(state)
        renderQuickFavorite(
            card = binding.cardFavHome,
            statusView = binding.tvFavHomeStatus,
            radiusView = binding.tvFavHomeRadius,
            ctaView = binding.tvFavHomeCta,
            favorite = state.homeFavorite,
            category = FavoriteCategory.HOME
        )
        renderQuickFavorite(
            card = binding.cardFavWork,
            statusView = binding.tvFavWorkStatus,
            radiusView = binding.tvFavWorkRadius,
            ctaView = binding.tvFavWorkCta,
            favorite = state.workFavorite,
            category = FavoriteCategory.WORK
        )
        renderQuickRecentTile(state)
        renderFullMapQuickDockStates(state)
    }

    private fun renderFullMapQuickDockStates(state: DashboardUiState) {
        renderFullMapQuickButton(
            button = binding.btnQuickWorkFullMap,
            labelView = binding.tvQuickWorkFullMap,
            dotView = binding.dotQuickWorkFullMap,
            favorite = state.workFavorite,
            category = FavoriteCategory.WORK
        )
        renderFullMapQuickButton(
            button = binding.btnQuickHomeFullMap,
            labelView = binding.tvQuickHomeFullMap,
            dotView = binding.dotQuickHomeFullMap,
            favorite = state.homeFavorite,
            category = FavoriteCategory.HOME
        )
    }

    private fun renderTelemetryBanner(state: DashboardUiState) {
        val gpsEnabled = GpsEnforcementHelper.isGpsProviderEnabled(this)
        val hasPerm = hasFineOrCoarseLocation()
        val telemetry = state.telemetry
        val closestActive = state.alarms
            .filter { it.isActive }
            .minByOrNull { it.lastDistanceMeters ?: Float.MAX_VALUE }

        if (closestActive != null) {
            binding.tvHeroTopLabel.text = closestActive.title
            val dist = closestActive.lastDistanceMeters
            val statusLine = when {
                !hasPerm || !gpsEnabled -> getString(R.string.hero_from_gps_off)
                dist == null -> getString(R.string.badge_waiting_gps)
                dist <= closestActive.radiusMeters -> getString(R.string.badge_inside_zone)
                else -> {
                    val distStr = DistanceFormatter.formatCompactDistance(dist)
                    val etaSec = telemetry.closestEtaSeconds
                    if (telemetry.closestAlarmId == closestActive.id && etaSec != null) {
                        val etaStr = NavigationAssistCalculator.formatEtaCompact(
                            context = this,
                            etaSeconds = etaSec,
                            isLiveSpeed = telemetry.isEtaFromLiveSpeed
                        )
                        "$distStr · $etaStr"
                    } else {
                        distStr
                    }
                }
            }
            binding.tvHeroFromStatus.text = statusLine

            val progressVal = when {
                dist == null -> 8
                dist <= closestActive.radiusMeters -> 100
                else -> {
                    val maxSpan = (closestActive.radiusMeters * 8f).coerceAtLeast(1500f)
                    ((1f - (dist / maxSpan)).coerceIn(0.06f, 1f) * 100f).toInt()
                }
            }
            binding.progressHeroProximity.visibility = View.VISIBLE
            binding.progressHeroProximity.setProgressCompat(progressVal, true)

            binding.btnHeroQuickPin.setImageResource(R.drawable.ic_close)
            binding.btnHeroQuickPin.backgroundTintList = null
            binding.btnHeroQuickPin.setBackgroundResource(R.drawable.bg_circle_coral_fab)
            binding.btnHeroQuickPin.contentDescription = getString(R.string.cd_hero_disarm)
            binding.btnHeroQuickPin.setOnClickListener {
                viewModel.deactivateAllAlarms {
                    PinWakeService.stopTracking(this)
                }
            }
            binding.cardHeroFromLocation.setOnClickListener {
                NavigationAssistHelper.launchTurnByTurnNavigation(
                    context = this,
                    latitude = closestActive.latitude,
                    longitude = closestActive.longitude,
                    label = closestActive.title,
                    alarmId = closestActive.id,
                    radiusMeters = closestActive.radiusMeters
                )
            }
        } else {
            binding.tvHeroTopLabel.setText(R.string.hero_from_label)
            if (!hasPerm || !gpsEnabled) {
                binding.tvHeroFromStatus.setText(R.string.hero_from_gps_off)
            } else {
                binding.tvHeroFromStatus.setText(R.string.hero_from_gps_ready)
            }
            binding.progressHeroProximity.visibility = View.GONE
            binding.btnHeroQuickPin.setImageResource(R.drawable.ic_add)
            binding.btnHeroQuickPin.backgroundTintList = null
            binding.btnHeroQuickPin.setBackgroundResource(R.drawable.bg_circle_coral_fab)
            binding.btnHeroQuickPin.contentDescription = getString(R.string.btn_new_alarm)
            binding.btnHeroQuickPin.setOnClickListener { openMapPicker() }
            binding.cardHeroFromLocation.setOnClickListener {
                enterFullMapMode()
                if (hasFineOrCoarseLocation()) {
                    centerHeroOnCurrentLocation(silentIfUnavailable = false)
                } else {
                    pendingCenterOnLocation = true
                    requestFineLocation()
                }
            }
        }

        binding.tvHeroRouteSummary.text = if (state.activeCount > 0) {
            getString(R.string.hero_summary_armed_format, state.activeCount)
        } else {
            getString(R.string.hero_summary_ready)
        }

        val showGpsBanner = !gpsEnabled
        val wasGpsBannerVisible = binding.cardGpsDisabledBanner.visibility == View.VISIBLE
        if (wasGpsBannerVisible != showGpsBanner) {
            TransitionHelper.animateLayoutChange(binding.sheetBodyContainer, 180L)
        }
        binding.cardGpsDisabledBanner.visibility = if (showGpsBanner) View.VISIBLE else View.GONE

        isHeroRadarActive = telemetry.isTracking && state.activeCount > 0
        if (isHeroRadarActive) {
            binding.viewHeroRadarDot.setBackgroundResource(R.drawable.bg_badge_emerald)
            startTelemetryDotPulse()
            binding.tvHeroRadarText.text = getString(R.string.hero_live_radar)
            binding.tvHeroRadarText.setTextColor(ContextCompat.getColor(this, R.color.accent_emerald))
            val currentSlide = when (sheetBehavior.state) {
                BottomSheetBehavior.STATE_COLLAPSED -> 0f
                BottomSheetBehavior.STATE_EXPANDED -> 1f
                else -> computedHalfSlideOffset
            }
            updateChromeForSlideOffset(currentSlide)
        } else {
            stopTelemetryDotPulse()
            binding.pillLiveRadar.alpha = 0f
            binding.pillLiveRadar.visibility = View.INVISIBLE
        }
    }

    private fun renderQuickRecentTile(state: DashboardUiState) {
        val latestTrip = state.recentTrips.firstOrNull()
        val cobaltSubColor = Color.parseColor("#DCE8FF")
        binding.cardPinNewAlarm.setBackgroundResource(R.drawable.bg_card_gradient_cobalt)
        binding.ivQuickRecentIcon.background = null
        ImageViewCompat.setImageTintList(
            binding.ivQuickRecentIcon,
            ColorStateList.valueOf(ContextCompat.getColor(this, R.color.white))
        )
        if (latestTrip == null) {
            binding.ivQuickRecentIcon.setImageResource(R.drawable.ic_pin_wake)
            binding.tvQuickRecentTitle.setText(R.string.btn_new_alarm)
            binding.tvQuickRecentSub.setText(R.string.fav_drop_on_map)
            binding.tvQuickRecentSub.setTextColor(cobaltSubColor)
            binding.tvQuickRecentBadge.visibility = View.GONE
            binding.tvPinNewCta.setText(R.string.carousel_cta_select)
            binding.cardPinNewAlarm.contentDescription = getString(R.string.btn_new_alarm)
            binding.cardPinNewAlarm.setOnClickListener { openMapPicker() }
            binding.cardPinNewAlarm.setOnLongClickListener(null)
        } else {
            binding.ivQuickRecentIcon.setImageResource(R.drawable.ic_replay)
            binding.tvQuickRecentTitle.text = latestTrip.alarmTitle
            binding.tvQuickRecentSub.setText(R.string.fav_quick_replay)
            binding.tvQuickRecentSub.setTextColor(cobaltSubColor)
            binding.tvQuickRecentBadge.visibility = View.VISIBLE
            binding.tvQuickRecentBadge.setBackgroundResource(R.drawable.bg_circle_translucent_white)
            binding.tvQuickRecentBadge.setTextColor(ContextCompat.getColor(this, R.color.white))
            binding.tvQuickRecentBadge.text =
                DistanceFormatter.formatCompactDistance(latestTrip.radiusMeters.toFloat())
            binding.tvPinNewCta.setText(R.string.carousel_cta_rearm)
            binding.cardPinNewAlarm.contentDescription = getString(R.string.cd_rearm_trip)
            binding.cardPinNewAlarm.setOnClickListener {
                if (!PermissionHelper.hasTrackingLocation(this)) {
                    Toast.makeText(this, R.string.perm_location_needed_to_arm, Toast.LENGTH_LONG).show()
                    requestFineLocation()
                    return@setOnClickListener
                }
                viewModel.replayTrip(latestTrip) { rearmed, hasAnyActive ->
                    if (hasAnyActive && PermissionHelper.hasTrackingLocation(this)) {
                        PinWakeService.startOrSync(this)
                        if (!GpsEnforcementHelper.isGpsProviderEnabled(this)) {
                            showGpsEnablePromptIfNeeded(mandatory = true)
                        } else {
                            PermissionHelper.promptMandatoryBackgroundReadinessIfNeeded(this)
                        }
                    }
                    Toast.makeText(
                        this,
                        getString(R.string.trip_rearmed_toast, rearmed.title),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            binding.cardPinNewAlarm.setOnLongClickListener {
                openMapPicker()
                true
            }
        }
    }

    private fun startTelemetryDotPulse() {
        if (heroRadarDotPulseAnimator?.isRunning != true) {
            heroRadarDotPulseAnimator = ObjectAnimator.ofFloat(
                binding.viewHeroRadarDot,
                View.ALPHA,
                1f,
                0.35f
            ).apply {
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                duration = 900L
                start()
            }
        }
    }

    private fun stopTelemetryDotPulse() {
        heroRadarDotPulseAnimator?.cancel()
        heroRadarDotPulseAnimator = null
        binding.viewHeroRadarDot.alpha = 1f
    }

    private fun renderQuickFavorite(
        card: View,
        statusView: TextView,
        radiusView: TextView,
        ctaView: TextView,
        favorite: GeoAlarmEntity?,
        category: FavoriteCategory
    ) {
        val cardBg = if (category == FavoriteCategory.HOME) {
            R.drawable.bg_card_gradient_coral
        } else {
            R.drawable.bg_card_gradient_violet
        }
        val ctaAccentColor = ContextCompat.getColor(
            this,
            if (category == FavoriteCategory.HOME) R.color.accent_coral else R.color.accent_violet
        )
        card.setBackgroundResource(cardBg)
        statusView.setTextColor(ContextCompat.getColor(this, R.color.white))

        if (favorite == null) {
            statusView.setText(R.string.fav_tap_to_pin)
            radiusView.visibility = View.GONE
            ctaView.setText(R.string.carousel_cta_pin)
            ctaView.setTextColor(ctaAccentColor)
            card.setOnClickListener {
                openMapPicker(defaultCategory = category)
            }
            card.setOnLongClickListener(null)
        } else {
            radiusView.visibility = View.VISIBLE
            radiusView.text = DistanceFormatter.formatCompactDistance(favorite.radiusMeters.toFloat())
            radiusView.setBackgroundResource(R.drawable.bg_circle_translucent_white)
            radiusView.setTextColor(ContextCompat.getColor(this, R.color.white))
            if (favorite.isActive) {
                statusView.setText(R.string.fav_armed)
                ctaView.setText(R.string.carousel_cta_armed)
                ctaView.setTextColor(ContextCompat.getColor(this, R.color.accent_emerald))
            } else {
                statusView.setText(R.string.fav_tap_to_arm)
                ctaView.setText(R.string.carousel_cta_arm)
                ctaView.setTextColor(ctaAccentColor)
            }
            card.setOnClickListener {
                if (category == FavoriteCategory.HOME || category == FavoriteCategory.WORK) {
                    if (selectedQuickNavCategory == category) {
                        selectedQuickNavCategory = null
                        focusedPlaceLockId = null
                    } else {
                        selectedQuickNavCategory = category
                        focusedPlaceLockId = favorite.id
                    }
                    val currentState = viewModel.uiState.value
                    renderFullMapQuickDockStates(currentState)
                    renderNavigationAssist(currentState)
                }
                val nextActive = !favorite.isActive
                if (nextActive && !PermissionHelper.hasTrackingLocation(this)) {
                    pendingArmAlarm = favorite
                    requestFineLocation()
                    return@setOnClickListener
                }
                viewModel.setAlarmActive(favorite, nextActive) { hasActive ->
                    if (hasActive && PermissionHelper.hasTrackingLocation(this)) {
                        PinWakeService.startOrSync(this)
                        if (nextActive && !GpsEnforcementHelper.isGpsProviderEnabled(this)) {
                            showGpsEnablePromptIfNeeded(mandatory = true)
                        } else if (nextActive) {
                            PermissionHelper.promptMandatoryBackgroundReadinessIfNeeded(this)
                        }
                    } else if (!hasActive) {
                        PinWakeService.stopTracking(this)
                    }
                }
            }
            card.setOnLongClickListener {
                openQuickEditForAlarm(favorite)
                true
            }
        }
    }

    private fun renderFullMapQuickButton(
        button: BlurView,
        labelView: TextView,
        dotView: View,
        favorite: GeoAlarmEntity?,
        category: FavoriteCategory
    ) {
        if (favorite == null) {
            button.updateLiquidGlassState(
                glassBackgroundRes = R.drawable.glass_pill,
                fallbackBackgroundRes = R.drawable.bg_luxury_glass_pill,
                overlayColor = Color.TRANSPARENT
            )
            labelView.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            dotView.setBackgroundResource(
                if (category == FavoriteCategory.HOME) R.drawable.bg_badge_emerald
                else R.drawable.bg_badge_cyan
            )
            dotView.alpha = 0.35f
            button.setOnClickListener {
                openMapPicker(defaultCategory = category)
            }
            button.setOnLongClickListener(null)
        } else {
            val isNavSelected = selectedQuickNavCategory == category
            val isHighlighted = favorite.isActive || favorite.id == focusedPlaceLockId || isNavSelected
            if (isHighlighted) {
                button.updateLiquidGlassState(
                    glassBackgroundRes = R.drawable.glass_pill,
                    fallbackBackgroundRes = R.drawable.bg_luxury_glass_pill_active,
                    overlayColor = ContextCompat.getColor(this, R.color.accent_emerald_tint)
                )
                labelView.setTextColor(ContextCompat.getColor(this, R.color.accent_emerald))
                dotView.setBackgroundResource(R.drawable.bg_badge_emerald)
                dotView.alpha = 1f
            } else {
                button.updateLiquidGlassState(
                    glassBackgroundRes = R.drawable.glass_pill,
                    fallbackBackgroundRes = R.drawable.bg_luxury_glass_pill,
                    overlayColor = Color.TRANSPARENT
                )
                labelView.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
                dotView.setBackgroundResource(
                    if (category == FavoriteCategory.HOME) R.drawable.bg_badge_emerald
                    else R.drawable.bg_badge_cyan
                )
                dotView.alpha = 0.9f
            }

            // First tap selects Home / Work and shows Navigate; second tap on the same button hides Navigate
            button.setOnClickListener {
                if (selectedQuickNavCategory == category) {
                    selectedQuickNavCategory = null
                    focusedPlaceLockId = null
                    lastHeroCameraKey = null
                } else {
                    selectedQuickNavCategory = category
                    focusedPlaceLockId = favorite.id
                    lastHeroCameraKey =
                        "alarm:full:${favorite.id}:${favorite.latitude}:${favorite.longitude}"
                    heroMap?.let { map ->
                        moveHeroCameraWithSheetPadding(
                            map = map,
                            lat = favorite.latitude,
                            lon = favorite.longitude,
                            zoom = 16.0,
                            animate = true
                        )
                    }
                }
                val currentState = viewModel.uiState.value
                renderFullMapQuickDockStates(currentState)
                renderNavigationAssist(currentState)
            }

            button.setOnLongClickListener {
                openQuickEditForAlarm(favorite)
                true
            }
        }
    }

    private fun renderNavigationAssist(state: DashboardUiState) {
        val targetAlarm = when (selectedQuickNavCategory) {
            FavoriteCategory.HOME -> state.homeFavorite
            FavoriteCategory.WORK -> state.workFavorite
            else -> null
        }

        val wasNavMode = binding.layoutWhereToNavActions.visibility == View.VISIBLE
        val willBeNavMode = targetAlarm != null

        if (targetAlarm == null) {
            if (wasNavMode != willBeNavMode) {
                TransitionHelper.animateLayoutChange(binding.btnWhereTo, 200L)
            }
            selectedQuickNavCategory = null
            stopOnDemandNavAssistUpdates()
            heroMap?.style?.let { style ->
                MapStyleHelper.ensureNavigationRouteLineLayer(
                    style = style,
                    sourceId = HERO_NAV_ROUTE_SOURCE_ID,
                    lineLayerId = HERO_NAV_ROUTE_LINE_ID,
                    fromLat = null,
                    fromLon = null,
                    toLat = null,
                    toLon = null,
                    visible = false,
                    belowLayerId = HERO_SAVED_PLACES_HALO_ID,
                    isDark = OpenFreeMapStyles.getSavedStyle(this).isDark
                )
            }

            binding.ivWhereToLeading.setImageResource(R.drawable.ic_search)
            ImageViewCompat.setImageTintList(
                binding.ivWhereToLeading,
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.accent_cyan_glow))
            )
            binding.ivWhereToLeading.contentDescription = getString(R.string.where_to_hint)
            binding.tvWhereToTitle.setText(R.string.where_to_hint)
            binding.tvWhereToSubtitle.setText(R.string.where_to_sub)
            binding.chipWhereToMap.visibility = View.VISIBLE
            binding.layoutWhereToNavActions.visibility = View.GONE
            binding.btnWhereTo.setOnClickListener { openMapPicker() }
            return
        }

        if (wasNavMode != willBeNavMode) {
            TransitionHelper.animateLayoutChange(binding.btnWhereTo, 200L)
        }

        val isHome = targetAlarm.favoriteCategory == FavoriteCategory.HOME
        binding.ivWhereToLeading.setImageResource(
            if (isHome) R.drawable.ic_home else R.drawable.ic_work
        )
        ImageViewCompat.setImageTintList(
            binding.ivWhereToLeading,
            ColorStateList.valueOf(
                ContextCompat.getColor(
                    this,
                    if (isHome) R.color.accent_emerald else R.color.accent_amber
                )
            )
        )
        binding.ivWhereToLeading.contentDescription = targetAlarm.title
        binding.tvWhereToTitle.text = targetAlarm.title

        val telemetry = state.telemetry
        val canUseServiceTelemetry = state.activeCount > 0 &&
            telemetry.isTracking &&
            telemetry.closestAlarmId == targetAlarm.id &&
            telemetry.lastLatitude != null &&
            telemetry.lastLongitude != null

        val fromLat: Double?
        val fromLon: Double?
        val subtitleText: String

        if (canUseServiceTelemetry) {
            fromLat = telemetry.lastLatitude
            fromLon = telemetry.lastLongitude
            val dist = telemetry.closestDistanceMeters
            val eta = telemetry.closestEtaSeconds
            if (dist != null) {
                val etaStr = NavigationAssistCalculator.formatEtaCompact(
                    context = this,
                    etaSeconds = eta,
                    isLiveSpeed = telemetry.isEtaFromLiveSpeed
                )
                subtitleText = "${DistanceFormatter.formatCompactDistance(dist)} · $etaStr"
            } else {
                val computed = NavigationAssistCalculator.computeMetrics(
                    currentLat = fromLat!!,
                    currentLon = fromLon!!,
                    currentSpeedMps = telemetry.lastSpeedMetersPerSec,
                    targetLat = targetAlarm.latitude,
                    targetLon = targetAlarm.longitude
                )
                val etaStr = NavigationAssistCalculator.formatEtaCompact(
                    context = this,
                    etaSeconds = computed.etaSeconds,
                    isLiveSpeed = computed.isLiveSpeedEta
                )
                subtitleText = "${DistanceFormatter.formatCompactDistance(computed.distanceMeters)} · $etaStr"
            }
        } else {
            val bestLoc = onDemandUserLocation
                ?: (if (hasFineOrCoarseLocation()) GpsEnforcementHelper.getBestLocation(this) else null)
            if (bestLoc != null) {
                fromLat = bestLoc.latitude
                fromLon = bestLoc.longitude
                val computed = NavigationAssistCalculator.computeMetrics(
                    currentLat = bestLoc.latitude,
                    currentLon = bestLoc.longitude,
                    currentSpeedMps = if (bestLoc.hasSpeed()) bestLoc.speed else null,
                    targetLat = targetAlarm.latitude,
                    targetLon = targetAlarm.longitude
                )
                val etaStr = NavigationAssistCalculator.formatEtaCompact(
                    context = this,
                    etaSeconds = computed.etaSeconds,
                    isLiveSpeed = computed.isLiveSpeedEta
                )
                subtitleText = "${DistanceFormatter.formatCompactDistance(computed.distanceMeters)} · $etaStr"
            } else {
                fromLat = null
                fromLon = null
                subtitleText = targetAlarm.address.ifBlank { getString(R.string.nav_assist_waiting_gps) }
            }
        }

        binding.tvWhereToSubtitle.text = subtitleText
        binding.chipWhereToMap.visibility = View.GONE
        binding.layoutWhereToNavActions.visibility = View.VISIBLE

        val launchTargetNav = {
            NavigationAssistHelper.launchTurnByTurnNavigation(
                context = this,
                latitude = targetAlarm.latitude,
                longitude = targetAlarm.longitude,
                label = targetAlarm.title,
                alarmId = targetAlarm.id,
                radiusMeters = targetAlarm.radiusMeters
            )
        }
        binding.btnWhereTo.setOnClickListener { launchTargetNav() }
        binding.btnWhereToNavigate.setOnClickListener { launchTargetNav() }

        heroMap?.style?.let { style ->
            MapStyleHelper.ensureNavigationRouteLineLayer(
                style = style,
                sourceId = HERO_NAV_ROUTE_SOURCE_ID,
                lineLayerId = HERO_NAV_ROUTE_LINE_ID,
                fromLat = fromLat,
                fromLon = fromLon,
                toLat = targetAlarm.latitude,
                toLon = targetAlarm.longitude,
                visible = true,
                belowLayerId = HERO_SAVED_PLACES_HALO_ID,
                isDark = OpenFreeMapStyles.getSavedStyle(this).isDark
            )
        }

        syncOnDemandNavAssistListener(state, hasTargetSelected = true)
    }

    @SuppressLint("MissingPermission")
    private fun syncOnDemandNavAssistListener(state: DashboardUiState, hasTargetSelected: Boolean) {
        val shouldPollOnDemand = isResumedForNavAssist &&
            hasTargetSelected &&
            state.activeCount == 0 &&
            hasFineOrCoarseLocation()

        if (!shouldPollOnDemand) {
            stopOnDemandNavAssistUpdates()
            return
        }

        val desiredIntervalMs = if (PreAlertPreferences.isBatterySaverEnabled(this)) 8_000L else 4_000L
        if (onDemandNavLocationListener != null && onDemandNavIntervalMs == desiredIntervalMs) {
            return
        }

        stopOnDemandNavAssistUpdates()
        val lm = getSystemService(LocationManager::class.java) ?: return
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                onDemandUserLocation = location
                if (!isDestroyed && !isFinishing) {
                    renderNavigationAssist(viewModel.uiState.value)
                }
            }

            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }

        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        var registeredAny = false
        providers.forEach { provider ->
            runCatching {
                if (lm.isProviderEnabled(provider)) {
                    lm.requestLocationUpdates(
                        provider,
                        desiredIntervalMs,
                        10f,
                        listener,
                        Looper.getMainLooper()
                    )
                    registeredAny = true
                }
            }
        }
        if (registeredAny) {
            onDemandNavLocationListener = listener
            onDemandNavIntervalMs = desiredIntervalMs
        }
    }

    private fun stopOnDemandNavAssistUpdates() {
        onDemandNavLocationListener?.let { listener ->
            runCatching { getSystemService(LocationManager::class.java)?.removeUpdates(listener) }
        }
        onDemandNavLocationListener = null
        onDemandNavIntervalMs = -1L
    }

    private fun showQuickAssignDialog(latitude: Double, longitude: Double) {
        quickAssignDialog?.dismiss()

        val dialogBinding = DialogQuickAssignPinBinding.inflate(layoutInflater)
        val dialog = BottomSheetDialog(this)
        dialog.setContentView(dialogBinding.root)
        TransitionHelper.configureBottomSheetDialog(dialog)
        dialog.setOnDismissListener {
            if (quickAssignDialog === dialog) {
                quickAssignDialog = null
            }
        }
        quickAssignDialog = dialog

        dialogBinding.tvQuickAssignCoords.text =
            String.format(Locale.US, "%.5f, %.5f", latitude, longitude)
        dialogBinding.tvQuickAssignAddress.text = getString(R.string.map_resolving_address)

        var selectedCategory = FavoriteCategory.HOME
        var userEditedTitle = false
        var isProgrammaticTitleUpdate = false
        var resolvedSuggestion = ""
        var resolvedAddressText = ""

        fun setProgrammaticTitle(value: String) {
            isProgrammaticTitleUpdate = true
            dialogBinding.etQuickAssignTitle.setText(value)
            dialogBinding.etQuickAssignTitle.setSelection(value.length)
            isProgrammaticTitleUpdate = false
        }

        fun applyCategoryTitleIfUntouched() {
            if (userEditedTitle) return
            when (selectedCategory) {
                FavoriteCategory.HOME -> setProgrammaticTitle(getString(R.string.fav_home))
                FavoriteCategory.WORK -> setProgrammaticTitle(getString(R.string.fav_work))
                FavoriteCategory.STATION -> setProgrammaticTitle(
                    resolvedSuggestion.ifBlank { getString(R.string.fav_station) }
                )
                FavoriteCategory.CUSTOM,
                FavoriteCategory.NONE -> if (resolvedSuggestion.isNotBlank()) {
                    setProgrammaticTitle(resolvedSuggestion)
                }
            }
        }

        dialogBinding.etQuickAssignTitle.doAfterTextChanged {
            if (!isProgrammaticTitleUpdate) {
                userEditedTitle = !it.isNullOrBlank()
            }
        }

        fun syncQuickAssignIcon() {
            val (iconRes, tintColorRes) = when (selectedCategory) {
                FavoriteCategory.HOME -> R.drawable.ic_home to R.color.accent_emerald
                FavoriteCategory.WORK -> R.drawable.ic_work to R.color.accent_amber
                FavoriteCategory.STATION -> R.drawable.ic_train to R.color.accent_cyan_glow
                FavoriteCategory.CUSTOM -> R.drawable.ic_star to R.color.accent_cyan_glow
                FavoriteCategory.NONE -> R.drawable.ic_alarm_bell to R.color.accent_cyan
            }
            dialogBinding.ivQuickAssignIcon.setImageResource(iconRes)
            dialogBinding.ivQuickAssignIcon.setColorFilter(
                ContextCompat.getColor(this, tintColorRes)
            )
        }

        dialogBinding.chipAssignHome.isChecked = true
        applyCategoryTitleIfUntouched()
        syncQuickAssignIcon()

        dialogBinding.chipGroupQuickAssign.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            selectedCategory = when (checkedId) {
                R.id.chipAssignHome -> FavoriteCategory.HOME
                R.id.chipAssignWork -> FavoriteCategory.WORK
                R.id.chipAssignStation -> FavoriteCategory.STATION
                R.id.chipAssignPin -> FavoriteCategory.NONE
                else -> FavoriteCategory.CUSTOM
            }
            applyCategoryTitleIfUntouched()
            syncQuickAssignIcon()
        }

        val radiusController = SmartRadiusPickerController(
            rootView = dialogBinding.includeQuickAssignRadius.root,
            initialRadiusMeters = 500
        )

        var selectedRingtoneUri: String? = null
        var selectedRingtoneTitle: String = getString(R.string.ringtone_default_alarm)
        dialogBinding.tvQuickAssignRingtone.text = selectedRingtoneTitle

        dialogBinding.rowQuickAssignRingtone.setOnClickListener {
            launchRingtonePicker(selectedRingtoneUri) { pickedUri, pickedTitle ->
                selectedRingtoneUri = pickedUri
                selectedRingtoneTitle = pickedTitle
                dialogBinding.tvQuickAssignRingtone.text = pickedTitle
            }
        }

        dialogBinding.rowQuickAssignAlarmToggle.setOnClickListener {
            dialogBinding.switchQuickAssignActive.isChecked =
                !dialogBinding.switchQuickAssignActive.isChecked
        }

        dialogBinding.rowQuickAssignVibrateToggle.setOnClickListener {
            dialogBinding.switchQuickAssignVibrate.isChecked =
                !dialogBinding.switchQuickAssignVibrate.isChecked
        }

        attachLuxuryPressFeedback(dialogBinding.btnQuickAssignConfirm)

        val lang = LanguageManager.getCurrentLanguageCode(this)
        viewModel.reverseGeocodeCoordinate(latitude, longitude, lang) { suggestedTitle, resolvedAddress ->
            if (isDestroyed || isFinishing || !dialog.isShowing) return@reverseGeocodeCoordinate
            resolvedSuggestion = suggestedTitle
            resolvedAddressText = resolvedAddress.ifBlank {
                getString(R.string.map_unknown_address, latitude, longitude)
            }
            dialogBinding.tvQuickAssignAddress.text = resolvedAddressText
            if (!userEditedTitle &&
                (selectedCategory == FavoriteCategory.STATION || selectedCategory == FavoriteCategory.CUSTOM)
            ) {
                applyCategoryTitleIfUntouched()
            }
        }

        dialogBinding.btnQuickAssignConfirm.setOnClickListener {
            val rawTitle = dialogBinding.etQuickAssignTitle.text?.toString()?.trim().orEmpty()
            val finalTitle = rawTitle.ifBlank {
                when (selectedCategory) {
                    FavoriteCategory.HOME -> getString(R.string.fav_home)
                    FavoriteCategory.WORK -> getString(R.string.fav_work)
                    FavoriteCategory.STATION -> getString(R.string.fav_station)
                    FavoriteCategory.CUSTOM,
                    FavoriteCategory.NONE -> resolvedSuggestion.ifBlank { getString(R.string.fav_custom) }
                }
            }
            val finalAddress = resolvedAddressText.ifBlank {
                getString(R.string.map_unknown_address, latitude, longitude)
            }
            val radiusMeters = radiusController.radiusMeters
            val canTrack = PermissionHelper.hasTrackingLocation(this)
            val activateAlarm = dialogBinding.switchQuickAssignActive.isChecked && canTrack

            if (dialogBinding.switchQuickAssignActive.isChecked && !canTrack) {
                Toast.makeText(this, R.string.perm_location_needed_to_arm, Toast.LENGTH_LONG).show()
                requestFineLocation()
            }

            viewModel.saveQuickAssignedLocation(
                category = selectedCategory,
                title = finalTitle,
                address = finalAddress,
                latitude = latitude,
                longitude = longitude,
                radiusMeters = radiusMeters,
                isActive = activateAlarm,
                vibrateEnabled = dialogBinding.switchQuickAssignVibrate.isChecked,
                ringtoneUri = selectedRingtoneUri,
                ringtoneTitle = selectedRingtoneTitle
            ) { savedId, hasAnyActive ->
                if (isDestroyed || isFinishing) return@saveQuickAssignedLocation
                focusedPlaceLockId = savedId
                lastHeroCameraKey = null
                if (hasAnyActive && PermissionHelper.hasTrackingLocation(this)) {
                    PinWakeService.startOrSync(this)
                    if (activateAlarm && GpsEnforcementHelper.isGpsProviderEnabled(this)) {
                        PermissionHelper.promptMandatoryBackgroundReadinessIfNeeded(this)
                    }
                } else if (!hasAnyActive) {
                    PinWakeService.stopTracking(this)
                }
                Toast.makeText(
                    this,
                    getString(R.string.quick_assign_saved_toast, finalTitle),
                    Toast.LENGTH_SHORT
                ).show()
                dialog.dismiss()
            }
        }

        dialog.show()
    }

    private fun openQuickEditForAlarm(alarm: GeoAlarmEntity) {
        QuickEditAlarmSheet(
            context = this,
            alarm = alarm,
            onPickRingtone = { currentUri, onPicked ->
                launchRingtonePicker(currentUri, onPicked)
            },
            onReverseGeocode = { lat, lon, code, onResult ->
                viewModel.reverseGeocodeCoordinate(lat, lon, code, onResult)
            },
            onMoveOnMap = { target ->
                openMapPicker(alarmId = target.id)
            },
            onSave = { updated ->
                viewModel.updateAlarmInline(updated) { hasAnyActive ->
                    if (hasAnyActive && PermissionHelper.hasTrackingLocation(this)) {
                        PinWakeService.startOrSync(this)
                    } else if (!hasAnyActive) {
                        PinWakeService.stopTracking(this)
                    }
                    Toast.makeText(
                        this,
                        getString(R.string.quick_edit_saved_toast, updated.title),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        ).show()
    }

    private fun launchRingtonePicker(
        currentUri: String?,
        onPicked: (uri: String?, title: String) -> Unit
    ) {
        pendingRingtoneCallback = onPicked
        val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
            putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
            putExtra(
                RingtoneManager.EXTRA_RINGTONE_EXISTING_URI,
                currentUri?.let { Uri.parse(it) }
            )
        }
        runCatching { ringtonePickerLauncher.launch(intent) }
    }

    private fun renderBrandUpdateIndicator(update: UpdateUiState) {
        val readyFile = update.downloadedApkFile?.takeIf { it.exists() }
        when {
            update.isDownloading -> {
                binding.ivBrandLogo.visibility = View.GONE
                binding.layoutBrandUpdateSlot.visibility = View.VISIBLE
                binding.progressBrandUpdate.visibility = View.VISIBLE
                binding.ivBrandUpdateArrow.visibility = View.VISIBLE
                binding.ivBrandUpdateArrow.setColorFilter(
                    ContextCompat.getColor(this, R.color.accent_cyan_glow)
                )
                binding.ivBrandUpdateArrow.contentDescription =
                    getString(R.string.cd_update_downloading_indicator)
                binding.pillBrandHeader.updateLiquidGlassState(
                    glassBackgroundRes = R.drawable.glass_pill,
                    fallbackBackgroundRes = R.drawable.bg_luxury_glass_pill,
                    overlayColor = Color.TRANSPARENT
                )
                binding.pillBrandHeader.isClickable = false
                binding.pillBrandHeader.isFocusable = false
                binding.pillBrandHeader.setOnClickListener(null)
                startBrandArrowPulse()
            }
            readyFile != null -> {
                stopBrandArrowPulse()
                binding.ivBrandLogo.visibility = View.GONE
                binding.layoutBrandUpdateSlot.visibility = View.VISIBLE
                binding.progressBrandUpdate.visibility = View.GONE
                binding.ivBrandUpdateArrow.visibility = View.VISIBLE
                binding.ivBrandUpdateArrow.alpha = 1f
                binding.ivBrandUpdateArrow.setColorFilter(
                    ContextCompat.getColor(this, R.color.accent_emerald)
                )
                binding.ivBrandUpdateArrow.contentDescription =
                    getString(R.string.cd_update_ready_arrow)
                binding.pillBrandHeader.updateLiquidGlassState(
                    glassBackgroundRes = R.drawable.glass_pill,
                    fallbackBackgroundRes = R.drawable.bg_luxury_glass_pill_active,
                    overlayColor = ContextCompat.getColor(this, R.color.accent_emerald_tint)
                )
                binding.pillBrandHeader.isClickable = true
                binding.pillBrandHeader.isFocusable = true
                binding.pillBrandHeader.setOnClickListener {
                    showInstallUpdateDialog(readyFile, update.availableUpdate)
                }
            }
            else -> {
                stopBrandArrowPulse()
                binding.ivBrandLogo.visibility = View.VISIBLE
                binding.layoutBrandUpdateSlot.visibility = View.GONE
                binding.progressBrandUpdate.visibility = View.GONE
                binding.pillBrandHeader.updateLiquidGlassState(
                    glassBackgroundRes = R.drawable.glass_pill,
                    fallbackBackgroundRes = R.drawable.bg_luxury_glass_pill,
                    overlayColor = Color.TRANSPARENT
                )
                binding.pillBrandHeader.isClickable = false
                binding.pillBrandHeader.isFocusable = false
                binding.pillBrandHeader.setOnClickListener(null)
            }
        }
    }

    private fun startBrandArrowPulse() {
        if (brandArrowPulseAnimator?.isRunning == true) return
        stopBrandArrowPulse()
        brandArrowPulseAnimator = ObjectAnimator.ofFloat(
            binding.ivBrandUpdateArrow,
            View.ALPHA,
            1f,
            0.35f
        ).apply {
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            duration = 700L
            start()
        }
    }

    private fun stopBrandArrowPulse() {
        brandArrowPulseAnimator?.cancel()
        brandArrowPulseAnimator = null
        binding.ivBrandUpdateArrow.alpha = 1f
    }

    private fun showInstallUpdateDialog(apkFile: File, updateInfo: AppUpdateInfo?) {
        installUpdateDialog?.dismiss()

        val dialogBinding = DialogInstallUpdateBinding.inflate(layoutInflater)
        val dialog = BottomSheetDialog(this)
        dialog.setContentView(dialogBinding.root)
        TransitionHelper.configureBottomSheetDialog(dialog)
        dialog.setOnDismissListener {
            if (installUpdateDialog === dialog) {
                installUpdateDialog = null
            }
        }
        installUpdateDialog = dialog

        val versionName = updateInfo?.versionName ?: BuildConfig.VERSION_NAME
        dialogBinding.tvInstallPromptVersion.text =
            getString(R.string.update_pill_version, versionName)
        dialogBinding.tvInstallPromptMessage.text =
            getString(R.string.update_install_prompt_message, versionName)

        val notes = updateInfo?.releaseNotes?.trim().orEmpty()
        if (notes.isNotBlank()) {
            dialogBinding.tvInstallPromptNotes.visibility = View.VISIBLE
            dialogBinding.tvInstallPromptNotes.text = notes
        } else {
            dialogBinding.tvInstallPromptNotes.visibility = View.GONE
        }

        attachLuxuryPressFeedback(dialogBinding.btnInstallLater)
        attachLuxuryPressFeedback(dialogBinding.btnInstallNow)

        dialogBinding.btnInstallLater.setOnClickListener {
            dialog.dismiss()
        }
        dialogBinding.btnInstallNow.setOnClickListener {
            dialog.dismiss()
            installDownloadedApk(apkFile)
        }

        dialog.show()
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

    private fun refreshSettingsAttentionDot() {
        val allGranted = PermissionHelper.checkStatus(this).allGranted
        binding.dotSettingsAttention.visibility = View.VISIBLE
        binding.dotSettingsAttention.setBackgroundResource(
            if (allGranted) R.drawable.bg_badge_emerald else R.drawable.bg_badge_amber
        )
    }

    private fun openSettings(scrollToUpdates: Boolean = false) {
        val intent = Intent(this, SettingsActivity::class.java).apply {
            putExtra(SettingsActivity.EXTRA_SCROLL_TO_UPDATES, scrollToUpdates)
        }
        TransitionHelper.startActivitySmooth(this, intent)
    }

    private fun requestFineLocation() {
        fineLocationLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        )
    }

    private fun syncTrackingServiceIfPossible() {
        if (PermissionHelper.hasTrackingLocation(this) && viewModel.uiState.value.activeCount > 0) {
            PinWakeService.startOrSync(this)
        }
    }

    private fun hasFineOrCoarseLocation(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED || ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun isRobolectric(): Boolean {
        return "robolectric".equals(Build.FINGERPRINT, ignoreCase = true)
    }

    private fun handleIncomingShareIntent(incoming: Intent?) {
        if (incoming == null) return
        val action = incoming.action
        if (action != Intent.ACTION_VIEW && action != Intent.ACTION_SEND) return

        val rawText = when (action) {
            Intent.ACTION_VIEW -> incoming.dataString
            Intent.ACTION_SEND -> incoming.getStringExtra(Intent.EXTRA_TEXT)
                ?: incoming.getStringExtra(Intent.EXTRA_SUBJECT)
            else -> null
        }?.trim().orEmpty()

        if (rawText.isBlank()) return

        val parsed = MapLinkParser.parse(rawText)
        val pickerIntent = Intent(this, MapPickerActivity::class.java).apply {
            putExtra(MapPickerActivity.EXTRA_DEFAULT_CATEGORY, FavoriteCategory.NONE.name)
            if (parsed != null) {
                putExtra(MapPickerActivity.EXTRA_SHARED_LAT, parsed.latitude)
                putExtra(MapPickerActivity.EXTRA_SHARED_LON, parsed.longitude)
                parsed.label?.let { putExtra(MapPickerActivity.EXTRA_SHARED_LABEL, it) }
            } else {
                putExtra(MapPickerActivity.EXTRA_SHARED_SEARCH_QUERY, rawText.take(120))
            }
        }
        TransitionHelper.startActivitySmooth(this, pickerIntent)
    }

    private fun openMapPicker(
        alarmId: Long = -1L,
        defaultCategory: FavoriteCategory = FavoriteCategory.NONE
    ) {
        val intent = Intent(this, MapPickerActivity::class.java).apply {
            if (alarmId > 0L) putExtra(MapPickerActivity.EXTRA_ALARM_ID, alarmId)
            putExtra(MapPickerActivity.EXTRA_DEFAULT_CATEGORY, defaultCategory.name)
        }
        TransitionHelper.startActivitySmooth(this, intent)
    }

    private fun checkGpsOnResume() {
        if (GpsEnforcementHelper.isGpsProviderEnabled(this)) {
            promptedGpsThisSession = false
            return
        }
        val hasActive = viewModel.uiState.value.activeCount > 0
        val mandatory = hasActive && PreAlertPreferences.isForcedGpsKeepOnEnabled(this)
        if (mandatory) {
            showGpsEnablePromptIfNeeded(mandatory = true)
        } else if (!promptedGpsThisSession) {
            promptedGpsThisSession = true
            showGpsEnablePromptIfNeeded(mandatory = false)
        }
    }

    private fun maybeHandlePromptEnableGpsIntent(incoming: Intent?) {
        if (incoming?.getBooleanExtra(EXTRA_PROMPT_ENABLE_GPS, false) == true &&
            !GpsEnforcementHelper.isGpsProviderEnabled(this)
        ) {
            showGpsEnablePromptIfNeeded(mandatory = true)
        }
    }

    private fun showGpsEnablePromptIfNeeded(mandatory: Boolean) {
        if (isDestroyed || isFinishing || isGpsDialogShowing) return
        if (GpsEnforcementHelper.isGpsProviderEnabled(this)) return
        isGpsDialogShowing = true
        GpsEnforcementHelper.showEnableGpsDialog(
            context = this,
            mandatoryForActiveTracking = mandatory,
            onOpenSettings = { isGpsDialogShowing = false },
            onDismissed = { isGpsDialogShowing = false }
        )
    }

    companion object {
        const val EXTRA_PROMPT_ENABLE_GPS = "extra_prompt_enable_gps"

        private const val MAP_HOLD_DURATION_MS = 1000L
        private const val HERO_GEOFENCE_SOURCE_ID = "pinwake-hero-geofence-source"
        private const val HERO_GEOFENCE_FILL_ID = "pinwake-hero-geofence-fill"
        private const val HERO_GEOFENCE_LINE_ID = "pinwake-hero-geofence-line"
        private const val HERO_SAVED_PLACES_SOURCE_ID = "pinwake-hero-saved-places-source"
        private const val HERO_SAVED_PLACES_HALO_ID = "pinwake-hero-saved-places-halo"
        private const val HERO_SAVED_PLACES_SYMBOL_ID = "pinwake-hero-saved-places-symbol"
        private const val HERO_NAV_ROUTE_SOURCE_ID = "pinwake-hero-nav-route-source"
        private const val HERO_NAV_ROUTE_LINE_ID = "pinwake-hero-nav-route-line"
    }
}
