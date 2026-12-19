package com.example.ui.nav

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.PinWakeApplication
import com.example.R
import com.example.data.local.entity.FavoriteCategory
import com.example.data.local.entity.GeoAlarmEntity
import com.example.data.local.entity.RoadAlertEntity
import com.example.data.local.entity.RoadAlertType
import com.example.data.local.entity.TripOutcome
import com.example.databinding.ActivityInAppNavigationBinding
import com.example.service.PinWakeService
import com.example.ui.common.TripAlertSettingsSheet
import com.example.util.CircleAlarmPreferences
import com.example.util.DistanceFormatter
import com.example.util.GpsEnforcementHelper
import com.example.util.InAppNavigationEngine
import com.example.util.LaneDirection
import com.example.util.ManeuverIconType
import com.example.util.MapStyleHelper
import com.example.util.NavLaneHint
import com.example.util.NavPoint
import com.example.util.NavProgressState
import com.example.util.NavRoute
import com.example.util.NavWaypoint
import com.example.util.NavigationAssistCalculator
import com.example.util.NavigationVoiceCoach
import com.example.util.OpenFreeMapStyle
import com.example.util.OpenFreeMapStyles
import com.example.util.PermissionHelper
import com.example.util.SafeMapLocationEngine
import com.example.util.ShareTripHelper
import com.example.util.ThemeManager
import com.example.util.TransitionHelper
import com.example.util.TravelProfile
import com.example.util.diagnostics.AppErrorLogger
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Job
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
import org.maplibre.geojson.Point
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

class InAppNavigationActivity : AppCompatActivity() {

    private lateinit var binding: ActivityInAppNavigationBinding
    private val repository by lazy { (application as PinWakeApplication).container.repository }
    private val safeLocationEngine by lazy { SafeMapLocationEngine(this) }
    private lateinit var locationManager: LocationManager
    private lateinit var voiceCoach: NavigationVoiceCoach

    private var navMap: MapLibreMap? = null
    private var loadedMapStyle: OpenFreeMapStyle? = null
    private var loaded3dBuildings: Boolean = false
    private var locationListener: LocationListener? = null
    private var routeFetchJob: Job? = null

    private var destLat: Double = 0.0
    private var destLon: Double = 0.0
    private var destLabel: String = ""
    private var alarmId: Long = -1L
    private var radiusMeters: Int = 500
    private var linkedAlarm: GeoAlarmEntity? = null

    private var travelProfile: TravelProfile = TravelProfile.DRIVING
    private var selectedRouteIndex: Int = 0
    private var alternativeRoutes: List<NavRoute> = emptyList()
    private var waypoints: List<NavWaypoint> = emptyList()
    private var activeRoadAlerts: List<RoadAlertEntity> = emptyList()
    private var currentRoute: NavRoute? = null
    private var lastProgressState: NavProgressState? = null
    private var latestUserLocation: Location? = null
    private var lastAcceptedLocation: Location? = null
    private var activeRouteRequestOrigin: NavPoint? = null
    private var isFetchingRoute = false
    private var lastRouteFetchMs = 0L
    private var isCameraFollowing = true
    private var isOverviewMode = false
    private var isStepsDrawerExpanded = false
    private val stepsAdapter = NavStepsAdapter()
    private val announcedAlertIds = HashSet<Long>()
    private var dismissedBannerAlertId: Long? = null
    private var isGpsDialogShowing = false
    private var sysTopInset = 0
    private var sysBottomInset = 0
    private var sysLeftInset = 0
    private var sysRightInset = 0
    private var lastNavUiUpdateElapsedMs = 0L
    private var lastOverlayGeofenceKey: String? = null
    private var lastOverlayAltKey: String? = null
    private var lastOverlayRouteKey: String? = null
    private var lastOverlayWaypointsKey: String? = null
    private var lastOverlayDestKey: String? = null
    private var lastOverlayAlertsKey: String? = null

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (hasLocationPermission()) {
            navMap?.style?.let { style ->
                if (style.isFullyLoaded) enableLocationPuck(style)
            }
            startLiveLocationUpdates()
            GpsEnforcementHelper.getBestLocation(this)?.let { loc ->
                latestUserLocation = loc
                requestRoute(loc.latitude, loc.longitude, force = true)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!TransitionHelper.isRobolectric()) {
            MapLibre.getInstance(this)
        }
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityInAppNavigationBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val initialStyle = OpenFreeMapStyles.getSavedStyle(this)
        loadedMapStyle = initialStyle
        ThemeManager.applySystemBarIcons(
            activity = this,
            isLightBackground = !initialStyle.isDark,
            isLightNavBar = !ThemeManager.isNightModeActive(this)
        )

        binding.navMapView.onCreate(savedInstanceState)
        locationManager = getSystemService(LocationManager::class.java)
        voiceCoach = NavigationVoiceCoach(this)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                TransitionHelper.finishSmooth(this@InAppNavigationActivity)
            }
        })

        destLat = intent.getDoubleExtra(EXTRA_DEST_LAT, 0.0)
        destLon = intent.getDoubleExtra(EXTRA_DEST_LON, 0.0)
        destLabel = intent.getStringExtra(EXTRA_DEST_LABEL).orEmpty().trim()
        alarmId = intent.getLongExtra(EXTRA_ALARM_ID, -1L)
        radiusMeters = intent.getIntExtra(EXTRA_RADIUS_METERS, 500).coerceIn(5, 20000)

        val profileRaw = intent.getStringExtra(EXTRA_TRAVEL_PROFILE).orEmpty()
        travelProfile = TravelProfile.entries.firstOrNull { it.name == profileRaw } ?: TravelProfile.DRIVING
        selectedRouteIndex = intent.getIntExtra(EXTRA_SELECTED_ROUTE_INDEX, 0).coerceAtLeast(0)
        val wpLats = intent.getDoubleArrayExtra(EXTRA_WAYPOINT_LATS)
        val wpLons = intent.getDoubleArrayExtra(EXTRA_WAYPOINT_LONS)
        val wpLabels = intent.getStringArrayListExtra(EXTRA_WAYPOINT_LABELS)
        if (wpLats != null && wpLons != null) {
            val count = minOf(wpLats.size, wpLons.size)
            waypoints = (0 until count).map { i ->
                NavWaypoint(
                    latitude = wpLats[i],
                    longitude = wpLons[i],
                    label = wpLabels?.getOrNull(i).orEmpty()
                )
            }
        }

        val resolvedDest = destLabel.ifBlank {
            getString(R.string.map_unknown_address, destLat, destLon)
        }
        binding.tvNavDestTitle.text = if (waypoints.isNotEmpty()) {
            val stopLabel = waypoints.first().label.ifBlank { getString(R.string.nav_stop_numbered, "1") }
            getString(R.string.nav_via_stop_format, stopLabel, resolvedDest)
        } else {
            getString(R.string.nav_hud_via_format, resolvedDest)
        }

        applyInsets()
        applyHudOrientationLayout(resources.configuration)
        setupHudAppearance()
        setupControls()
        loadLinkedAlarmIfAny()
        observeRoadAlerts()
        setupMap()

        if (hasLocationPermission()) {
            latestUserLocation = GpsEnforcementHelper.getBestLocation(this)
        } else if (!TransitionHelper.isRobolectric()) {
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
        latestUserLocation?.let { loc ->
            requestRoute(loc.latitude, loc.longitude, force = true)
        } ?: run {
            currentRoute = null
            renderWaitingGpsState()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyHudOrientationLayout(newConfig)
        ViewCompat.requestApplyInsets(binding.navRoot)
    }

    private fun applyInsets() {
        val density = resources.displayMetrics.density
        val baseTopMargin = (12f * density).toInt()
        val baseBottomPad = binding.navBottomHudContent.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.navRoot) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            sysTopInset = sysBars.top
            sysBottomInset = sysBars.bottom
            sysLeftInset = sysBars.left
            sysRightInset = sysBars.right

            val hudParams = binding.cardManeuverHud.layoutParams as
                androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
            val targetTop = baseTopMargin + sysBars.top
            val sideInsetMargin = (14f * density).toInt()
            val targetStart = sideInsetMargin + sysBars.left
            val targetEnd = sideInsetMargin + sysBars.right
            if (hudParams.topMargin != targetTop ||
                hudParams.marginStart != targetStart ||
                hudParams.marginEnd != targetEnd
            ) {
                hudParams.topMargin = targetTop
                hudParams.marginStart = targetStart
                hudParams.marginEnd = targetEnd
                binding.cardManeuverHud.layoutParams = hudParams
            }

            val targetBottomPad = baseBottomPad + sysBars.bottom
            if (binding.navBottomHudContent.paddingBottom != targetBottomPad) {
                binding.navBottomHudContent.updatePadding(bottom = targetBottomPad)
            }

            val scrimParams = binding.navTopScrim.layoutParams
            val targetScrimHeight = (98f * density).toInt() + sysBars.top
            if (scrimParams.height != targetScrimHeight) {
                scrimParams.height = targetScrimHeight
                binding.navTopScrim.layoutParams = scrimParams
            }
            insets
        }
    }

    private fun applyHudOrientationLayout(config: Configuration) {
        val isLandscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
        val density = resources.displayMetrics.density
        val marginH = (14f * density).toInt()
        val set = ConstraintSet()
        set.clone(binding.navRoot)

        set.clear(R.id.cardManeuverHud, ConstraintSet.START)
        set.clear(R.id.cardManeuverHud, ConstraintSet.END)
        set.connect(R.id.cardManeuverHud, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, marginH + sysLeftInset)
        set.connect(R.id.cardManeuverHud, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, marginH + sysRightInset)

        set.clear(R.id.cardNavBottomHud, ConstraintSet.START)
        set.clear(R.id.cardNavBottomHud, ConstraintSet.END)
        set.connect(R.id.cardNavBottomHud, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, 0)
        set.connect(R.id.cardNavBottomHud, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, 0)

        set.clear(R.id.layoutNavSpeedGroup, ConstraintSet.BOTTOM)
        set.clear(R.id.layoutNavSpeedGroup, ConstraintSet.START)
        set.clear(R.id.btnRecenterNav, ConstraintSet.BOTTOM)
        set.clear(R.id.btnRecenterNav, ConstraintSet.START)
        set.clear(R.id.layoutNavQuickTools, ConstraintSet.TOP)
        set.clear(R.id.layoutNavQuickTools, ConstraintSet.BOTTOM)
        set.clear(R.id.layoutNavQuickTools, ConstraintSet.END)

        set.connect(R.id.layoutNavSpeedGroup, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, marginH + sysLeftInset)
        set.connect(R.id.btnRecenterNav, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, marginH + sysLeftInset)
        set.connect(R.id.btnRecenterNav, ConstraintSet.BOTTOM, R.id.layoutNavSpeedGroup, ConstraintSet.TOP, (8f * density).toInt())
        set.connect(R.id.layoutNavQuickTools, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END, marginH + sysRightInset)

        if (isLandscape) {
            set.constrainPercentWidth(R.id.cardManeuverHud, 0.45f)
            set.setHorizontalBias(R.id.cardManeuverHud, 0f)
            set.constrainPercentWidth(R.id.cardNavBottomHud, 0.50f)
            set.setHorizontalBias(R.id.cardNavBottomHud, 1f)
            set.connect(R.id.layoutNavSpeedGroup, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM, (14f * density).toInt() + sysBottomInset)
            set.connect(R.id.layoutNavQuickTools, ConstraintSet.BOTTOM, R.id.cardNavBottomHud, ConstraintSet.TOP, (8f * density).toInt())
            set.constrainedHeight(R.id.layoutNavQuickTools, false)
        } else {
            set.constrainPercentWidth(R.id.cardManeuverHud, 1f)
            set.setHorizontalBias(R.id.cardManeuverHud, 0.5f)
            set.constrainPercentWidth(R.id.cardNavBottomHud, 1f)
            set.setHorizontalBias(R.id.cardNavBottomHud, 0.5f)
            set.connect(R.id.layoutNavSpeedGroup, ConstraintSet.BOTTOM, R.id.cardNavBottomHud, ConstraintSet.TOP, (12f * density).toInt())
            set.connect(R.id.layoutNavQuickTools, ConstraintSet.TOP, R.id.cardNavAlertBanner, ConstraintSet.BOTTOM, (8f * density).toInt())
            set.connect(R.id.layoutNavQuickTools, ConstraintSet.BOTTOM, R.id.cardNavBottomHud, ConstraintSet.TOP, (10f * density).toInt())
            set.setVerticalBias(R.id.layoutNavQuickTools, 1f)
            set.constrainedHeight(R.id.layoutNavQuickTools, true)
        }
        set.applyTo(binding.navRoot)

        val gapPx = (8f * density).toInt()
        binding.layoutNavQuickTools.orientation =
            if (isLandscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        binding.layoutNavQuickTools.gravity =
            if (isLandscape) Gravity.CENTER_VERTICAL else Gravity.END
        for (i in 0 until binding.layoutNavQuickTools.childCount) {
            val child = binding.layoutNavQuickTools.getChildAt(i)
            val lp = child.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
            lp.topMargin = if (!isLandscape && i > 0) gapPx else 0
            lp.marginStart = if (isLandscape && i > 0) gapPx else 0
            child.layoutParams = lp
        }
    }

    private fun setupHudAppearance() {
        binding.cardManeuverHud.apply {
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            setBackgroundResource(R.drawable.bg_nav_maneuver_cockpit)
        }
        binding.cardNavAlertBanner.setBackgroundResource(R.drawable.bg_liquid_glass_card)
        binding.btnNavCompass.setBackgroundResource(R.drawable.glass_circle_fallback)
        binding.btnNavOverview.setBackgroundResource(R.drawable.glass_pill_fallback)
        binding.btnToggleProfile.setBackgroundResource(R.drawable.glass_pill_fallback)
        binding.pillNavSpeed.setBackgroundResource(R.drawable.glass_pill_fallback)
        binding.btnRecenterNav.setBackgroundResource(R.drawable.glass_pill_fallback)
        binding.cardNavBottomHud.apply {
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            setBackgroundResource(R.drawable.bg_uber_nav_sheet)
        }
        binding.btnNavShareEta.apply {
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }
        binding.btnToggleVoice.apply {
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }
        renderVoiceToggle()
        renderRecenterButton()
        renderOverviewButton()
    }

    private fun setupControls() {
        binding.btnNavBack.setOnClickListener { TransitionHelper.finishSmooth(this) }
        binding.btnEndNavigation.setOnClickListener { endTripAndFinish() }

        listOf(
            binding.btnNavBack,
            binding.btnEndNavigation,
            binding.btnToggleProfile,
            binding.btnToggleVoice,
            binding.btnNavShareEta,
            binding.btnRecenterNav,
            binding.btnNavCompass,
            binding.btnNavOverview,
            binding.btnNavReportAlert,
            binding.btnNavWakeAlarmToggle
        ).forEach { TransitionHelper.attachLuxuryPressFeedback(it) }

        binding.btnToggleVoice.setOnClickListener {
            voiceCoach.isMuted = !voiceCoach.isMuted
            renderVoiceToggle()
        }

        binding.btnNavShareEta.setOnClickListener {
            shareLiveEta()
        }

        binding.btnToggleProfile.setOnClickListener {
            travelProfile = when (travelProfile) {
                TravelProfile.DRIVING -> TravelProfile.CYCLING
                TravelProfile.CYCLING -> TravelProfile.WALKING
                TravelProfile.WALKING -> TravelProfile.DRIVING
            }
            selectedRouteIndex = 0
            renderProfileToggle()
            val loc = latestUserLocation
            if (loc != null) {
                requestRoute(loc.latitude, loc.longitude, force = true)
            }
        }

        binding.btnNavCompass.setOnClickListener {
            val map = navMap ?: return@setOnClickListener
            isCameraFollowing = false
            isOverviewMode = false
            renderRecenterButton()
            renderOverviewButton()
            val currentPos = map.cameraPosition
            val resetPos = CameraPosition.Builder(currentPos)
                .bearing(0.0)
                .build()
            map.animateCamera(CameraUpdateFactory.newCameraPosition(resetPos), 450)
        }

        binding.btnNavOverview.setOnClickListener {
            toggleOverviewMode()
        }

        binding.btnNavReportAlert.setOnClickListener {
            showReportRoadAlertDialog()
        }

        binding.btnNavAlertDismiss.setOnClickListener {
            val loc = latestUserLocation
            if (loc != null) {
                val nearest = activeRoadAlerts.minByOrNull { alert ->
                    NavigationAssistCalculator.computeDistanceAndBearing(
                        loc.latitude, loc.longitude, alert.latitude, alert.longitude
                    ).first
                }
                dismissedBannerAlertId = nearest?.id
            }
            binding.cardNavAlertBanner.visibility = View.GONE
        }

        binding.btnRecenterNav.setOnClickListener {
            if (!GpsEnforcementHelper.isGpsProviderEnabled(this)) {
                showGpsEnablePromptIfNeeded(mandatory = linkedAlarm?.isActive == true)
            }
            isCameraFollowing = true
            isOverviewMode = false
            renderRecenterButton()
            renderOverviewButton()
            val loc = latestUserLocation
            if (loc != null) {
                val bearing = if (loc.hasBearing() && loc.speed >= 0.8f) {
                    loc.bearing
                } else {
                    NavigationAssistCalculator.computeDistanceAndBearing(
                        loc.latitude, loc.longitude, destLat, destLon
                    ).second
                }
                moveFollowCamera(loc.latitude, loc.longitude, bearing, animate = true)
            } else {
                moveFollowCamera(destLat, destLon, 0f, animate = true)
            }
        }

        binding.btnNavWakeAlarmToggle.setOnClickListener {
            showPinWakeBeforeArrivalDialog()
        }

        binding.rvNavSteps.apply {
            layoutManager = LinearLayoutManager(this@InAppNavigationActivity)
            adapter = stepsAdapter
        }

        binding.layoutNavStepsHeader.setOnClickListener {
            if (stepsAdapter.itemCount == 0) return@setOnClickListener
            isStepsDrawerExpanded = !isStepsDrawerExpanded
            TransitionHelper.animateLayoutChange(binding.cardNavBottomHud, 180L)
            binding.rvNavSteps.visibility = if (isStepsDrawerExpanded) View.VISIBLE else View.GONE
            binding.ivNavStepsChevron.animate()
                .rotation(if (isStepsDrawerExpanded) 180f else 0f)
                .setDuration(180L)
                .start()
        }

        renderVoiceToggle()
        renderProfileToggle()
        renderRecenterButton()
        renderOverviewButton()
        renderWakeStatusBadge()
        renderUpcomingSteps(emptyList())
    }

    private fun observeRoadAlerts() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    repository.activeRoadAlerts.collect { alerts ->
                        val now = System.currentTimeMillis()
                        activeRoadAlerts = alerts.filter { it.expiresAt > now }
                        updateMapOverlays(lastProgressState)
                        evaluateProximityAlertBanner()
                    }
                }
                launch {
                    while (true) {
                        kotlinx.coroutines.delay(30_000L)
                        val now = System.currentTimeMillis()
                        val filtered = activeRoadAlerts.filter { it.expiresAt > now }
                        if (filtered.size != activeRoadAlerts.size) {
                            activeRoadAlerts = filtered
                            updateMapOverlays(lastProgressState)
                            evaluateProximityAlertBanner()
                        }
                    }
                }
            }
        }
    }

    private fun loadLinkedAlarmIfAny() {
        if (alarmId <= 0L) {
            renderWakeStatusBadge()
            return
        }
        lifecycleScope.launch {
            linkedAlarm = repository.getAlarmById(alarmId)
            linkedAlarm?.let { alarm ->
                radiusMeters = alarm.radiusMeters.coerceIn(5, 20000)
                if (destLabel.isBlank()) {
                    destLabel = alarm.title
                    binding.tvNavDestTitle.text = if (waypoints.isNotEmpty()) {
                        val stopLabel = waypoints.first().label.ifBlank { getString(R.string.nav_stop_numbered, "1") }
                        getString(R.string.nav_via_stop_format, stopLabel, destLabel)
                    } else {
                        getString(R.string.nav_hud_via_format, destLabel)
                    }
                }
                updateMapOverlays(lastProgressState)
            }
            renderWakeStatusBadge()
        }
    }

    private fun endTripAndFinish() {
        val alarm = linkedAlarm
        if (alarm != null && alarm.isActive) {
            lifecycleScope.launch {
                repository.recordTripOutcome(alarm, TripOutcome.CANCELLED)
                CircleAlarmPreferences.clearActiveCircleAlarmIdIfMatches(this@InAppNavigationActivity, alarm.id)
                repository.setAlarmActive(alarm.id, false, null)
                if (repository.getActiveAlarmsOnce().isEmpty()) {
                    PinWakeService.stopTracking(this@InAppNavigationActivity)
                } else {
                    PinWakeService.startOrSync(this@InAppNavigationActivity)
                }
                TransitionHelper.finishSmooth(this@InAppNavigationActivity)
            }
        } else {
            TransitionHelper.finishSmooth(this)
        }
    }

    private fun showPinWakeBeforeArrivalDialog() {
        val alarm = linkedAlarm
        TripAlertSettingsSheet(
            context = this,
            destinationTitle = destLabel.ifBlank { getString(R.string.nav_title) },
            initialRadiusMeters = alarm?.radiusMeters ?: radiusMeters,
            initialAlertEnabled = alarm?.isActive == true,
            initialVibrateEnabled = alarm?.vibrateEnabled ?: true,
            initialRingtoneUri = alarm?.ringtoneUri,
            initialRingtoneTitle = alarm?.ringtoneTitle,
            onConfirmStart = { selection ->
                if (!selection.alertEnabled) {
                    val activeAlarm = linkedAlarm
                    if (activeAlarm != null && activeAlarm.isActive) {
                        lifecycleScope.launch {
                            repository.recordTripOutcome(activeAlarm, TripOutcome.CANCELLED)
                            CircleAlarmPreferences.clearActiveCircleAlarmIdIfMatches(
                                this@InAppNavigationActivity,
                                activeAlarm.id
                            )
                            repository.setAlarmActive(activeAlarm.id, false, null)
                            linkedAlarm = repository.getAlarmById(activeAlarm.id)
                            if (repository.getActiveAlarmsOnce().isEmpty()) {
                                PinWakeService.stopTracking(this@InAppNavigationActivity)
                            } else {
                                PinWakeService.startOrSync(this@InAppNavigationActivity)
                            }
                            renderWakeStatusBadge()
                            Toast.makeText(
                                this@InAppNavigationActivity,
                                R.string.nav_wake_disarmed_toast,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                } else {
                    armWakeAlarmBeforeArrival(
                        chosenRadiusMeters = selection.radiusMeters,
                        vibrateEnabled = selection.vibrateEnabled,
                        ringtoneUri = selection.ringtoneUri,
                        ringtoneTitle = selection.ringtoneTitle
                    )
                }
            }
        ).show()
    }

    private fun armWakeAlarmBeforeArrival(
        chosenRadiusMeters: Int,
        vibrateEnabled: Boolean = true,
        ringtoneUri: String? = null,
        ringtoneTitle: String? = null
    ) {
        if (!PermissionHelper.hasTrackingLocation(this)) {
            Toast.makeText(this, R.string.perm_location_needed_to_arm, Toast.LENGTH_LONG).show()
            return
        }
        if (!PermissionHelper.hasNotificationPermission(this) &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        lifecycleScope.launch {
            val existing = linkedAlarm
            val finalAlarm = if (existing != null) {
                val updated = existing.copy(
                    radiusMeters = chosenRadiusMeters.coerceIn(5, 20000),
                    isActive = true,
                    vibrateEnabled = vibrateEnabled,
                    ringtoneUri = ringtoneUri,
                    ringtoneTitle = ringtoneTitle,
                    lastDistanceMeters = null,
                    snoozedUntilMs = 0L
                )
                repository.saveAlarm(updated)
                repository.getAlarmById(existing.id) ?: updated
            } else {
                val title = destLabel.ifBlank { getString(R.string.nav_title) }
                val address = getString(R.string.map_unknown_address, destLat, destLon)
                val created = GeoAlarmEntity(
                    title = title.take(120),
                    address = address,
                    latitude = destLat,
                    longitude = destLon,
                    radiusMeters = chosenRadiusMeters.coerceIn(5, 20000),
                    isActive = true,
                    isFavorite = false,
                    favoriteCategory = FavoriteCategory.NONE,
                    vibrateEnabled = vibrateEnabled,
                    ringtoneUri = ringtoneUri,
                    ringtoneTitle = ringtoneTitle
                )
                val newId = repository.saveAlarm(created)
                alarmId = newId
                repository.getAlarmById(newId) ?: created.copy(id = newId)
            }
            linkedAlarm = finalAlarm
            radiusMeters = chosenRadiusMeters.coerceIn(5, 20000)
            PinWakeService.startOrSync(this@InAppNavigationActivity)
            updateMapOverlays(lastProgressState)
            renderWakeStatusBadge()
            Toast.makeText(
                this@InAppNavigationActivity,
                getString(R.string.nav_wake_armed_toast, radiusMeters),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun setupMap() {
        if (TransitionHelper.isRobolectric()) return
        val styleOption = OpenFreeMapStyles.getSavedStyle(this)
        val enable3d = OpenFreeMapStyles.is3dBuildingsEnabled(this)
        AppErrorLogger.recordBreadcrumb("NavMap", "setupMap style=${styleOption.name} 3d=$enable3d alarmId=$alarmId")

        binding.navMapView.getMapAsync { map ->
            if (isDestroyed || isFinishing) return@getMapAsync
            AppErrorLogger.recordBreadcrumb("NavMap", "getMapAsync ready")
            navMap = map
            MapStyleHelper.configureHighPrecisionMap(
                context = this,
                mapView = binding.navMapView,
                map = map,
                allowGestures = true
            )

            map.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                    if (isCameraFollowing || isOverviewMode) {
                        isCameraFollowing = false
                        isOverviewMode = false
                        renderRecenterButton()
                        renderOverviewButton()
                    }
                }
            }

            map.addOnCameraMoveListener {
                val bearing = map.cameraPosition.bearing.toFloat()
                binding.ivNavCompass.rotation = -bearing
            }

            map.addOnMapClickListener { point ->
                val screenPt = map.projection.toScreenLocation(point)
                val alertFeatures = map.queryRenderedFeatures(screenPt, NAV_ALERTS_SYMBOL_ID)
                val clickedAlertId = alertFeatures.firstOrNull()?.getNumberProperty("alertId")?.toLong()
                if (clickedAlertId != null && clickedAlertId > 0L) {
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.report_dismiss_prompt)
                        .setPositiveButton(R.string.report_dismiss_yes) { _, _ ->
                            lifecycleScope.launch { repository.dismissRoadAlert(clickedAlertId) }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                    true
                } else {
                    false
                }
            }

            val startLat = latestUserLocation?.latitude ?: destLat
            val startLon = latestUserLocation?.longitude ?: destLon
            map.cameraPosition = CameraPosition.Builder()
                .target(LatLng(startLat, startLon))
                .zoom(16.6)
                .tilt(if (enable3d) 48.0 else 36.0)
                .build()

            applyNavMapStyle(styleOption, enable3d)
        }
    }

    private fun applyNavMapStyle(styleOption: OpenFreeMapStyle, enable3d: Boolean) {
        val map = navMap ?: return
        loadedMapStyle = styleOption
        loaded3dBuildings = enable3d
        ThemeManager.applySystemBarIcons(
            activity = this,
            isLightBackground = !styleOption.isDark,
            isLightNavBar = !ThemeManager.isNightModeActive(this)
        )

        map.setStyle(Style.Builder().fromUri(styleOption.styleUrl)) { style ->
            if (isDestroyed || isFinishing) return@setStyle
            resetOverlayCacheKeys()
            MapStyleHelper.applyGoogleNavigationStyling(
                style = style,
                mode = styleOption,
                enable3dBuildings = enable3d
            )
            enableLocationPuck(style)
            updateMapOverlays(lastProgressState, forceRefresh = true)
        }
    }

    private fun resetOverlayCacheKeys() {
        lastOverlayGeofenceKey = null
        lastOverlayAltKey = null
        lastOverlayRouteKey = null
        lastOverlayWaypointsKey = null
        lastOverlayDestKey = null
        lastOverlayAlertsKey = null
    }

    @SuppressLint("MissingPermission")
    private fun enableLocationPuck(style: Style) {
        if (!hasLocationPermission()) return
        val map = navMap ?: return
        runCatching {
            val puckPulse = ContextCompat.getColor(this, R.color.uber_blue)
            val options = LocationComponentOptions.builder(this)
                .pulseEnabled(true)
                .pulseColor(puckPulse)
                .gpsDrawable(R.drawable.ic_nav_puck_3d)
                .bearingDrawable(R.drawable.ic_nav_puck_3d)
                .accuracyColor(ContextCompat.getColor(this, R.color.geofence_fill))
                .build()

            val activation = LocationComponentActivationOptions.builder(this, style)
                .locationComponentOptions(options)
                .useDefaultLocationEngine(false)
                .locationEngine(safeLocationEngine)
                .build()

            map.locationComponent.apply {
                activateLocationComponent(activation)
                isLocationComponentEnabled = true
                cameraMode = CameraMode.NONE
                renderMode = RenderMode.COMPASS
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLiveLocationUpdates() {
        if (!hasLocationPermission()) return
        if (locationListener != null) return

        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                onNewLocation(location)
            }

            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }

        var registered = false
        GpsEnforcementHelper.supportedProviders(locationManager, includePassive = false).forEach { provider ->
            runCatching {
                locationManager.requestLocationUpdates(
                    provider,
                    1_000L,
                    2f,
                    listener,
                    Looper.getMainLooper()
                )
                registered = true
            }
        }
        if (registered) {
            locationListener = listener
        }
        GpsEnforcementHelper.getBestLocation(this)?.let { onNewLocation(it) }
    }

    private fun stopLiveLocationUpdates() {
        locationListener?.let { listener ->
            runCatching { locationManager.removeUpdates(listener) }
        }
        locationListener = null
    }

    private fun shouldAcceptLocationFix(candidate: Location): Boolean {
        val prev = lastAcceptedLocation ?: return GpsEnforcementHelper.isValidCoordinate(candidate)
        return GpsEnforcementHelper.isBetterLocation(candidate, prev)
    }

    private fun onNewLocation(location: Location) {
        if (isDestroyed || isFinishing) return
        if (!GpsEnforcementHelper.isValidCoordinate(location)) return
        if (!shouldAcceptLocationFix(location)) return
        lastAcceptedLocation = location
        latestUserLocation = location

        val route = currentRoute
        if (route == null) {
            if (!isFetchingRoute) {
                requestRoute(location.latitude, location.longitude, force = true)
            } else {
                val origin = activeRouteRequestOrigin
                if (origin != null) {
                    val movedMeters = NavigationAssistCalculator.computeDistanceAndBearing(
                        origin.latitude,
                        origin.longitude,
                        location.latitude,
                        location.longitude
                    ).first
                    if (movedMeters > 120f) {
                        requestRoute(location.latitude, location.longitude, force = true)
                    }
                }
            }
            return
        }

        val elapsedNow = android.os.SystemClock.elapsedRealtime()
        if (lastProgressState != null && elapsedNow - lastNavUiUpdateElapsedMs < MIN_NAV_UI_UPDATE_MS) {
            return
        }
        lastNavUiUpdateElapsedMs = elapsedNow

        val speedMps = if (location.hasSpeed()) location.speed else null
        val progress = InAppNavigationEngine.computeProgress(
            route = route,
            currentLat = location.latitude,
            currentLon = location.longitude,
            currentSpeedMps = speedMps,
            geofenceRadiusMeters = radiusMeters
        )

        renderProgress(route, progress, speedMps)
        updateMapOverlays(progress)

        if (isCameraFollowing && !isOverviewMode) {
            val camBearing = if (location.hasBearing() && (speedMps ?: 0f) >= 0.8f) {
                location.bearing
            } else {
                progress.activeBearingDegrees
            }
            moveFollowCamera(
                lat = location.latitude,
                lon = location.longitude,
                bearing = camBearing,
                animate = true
            )
        }

        if (progress.shouldReroute && !isFetchingRoute) {
            val now = System.currentTimeMillis()
            if (now - lastRouteFetchMs >= REROUTE_COOLDOWN_MS) {
                binding.layoutNextStepStrip.visibility = View.VISIBLE
                binding.tvNextStepInstruction.text = getString(R.string.nav_rerouting)
                requestRoute(location.latitude, location.longitude, force = false)
            }
        }
    }

    private fun requestRoute(fromLat: Double, fromLon: Double, force: Boolean) {
        if (!fromLat.isFinite() || !fromLon.isFinite() || !destLat.isFinite() || !destLon.isFinite()) return
        val now = System.currentTimeMillis()
        if (!force && (isFetchingRoute || now - lastRouteFetchMs < REROUTE_COOLDOWN_MS)) return

        routeFetchJob?.cancel()
        isFetchingRoute = true
        activeRouteRequestOrigin = NavPoint(fromLat, fromLon)
        lastRouteFetchMs = now
        binding.progressRouteFetch.visibility = View.VISIBLE

        routeFetchJob = lifecycleScope.launch {
            val routes = repository.fetchNavigationRoutes(
                fromLat = fromLat,
                fromLon = fromLon,
                toLat = destLat,
                toLon = destLon,
                waypoints = waypoints,
                profile = travelProfile,
                alternatives = waypoints.isEmpty()
            )
            if (isDestroyed || isFinishing) return@launch
            isFetchingRoute = false
            binding.progressRouteFetch.visibility = View.GONE
            val chosenIdx = selectedRouteIndex.coerceIn(0, (routes.size - 1).coerceAtLeast(0))
            val fetched = routes[chosenIdx]
            alternativeRoutes = routes.filterIndexed { i, _ -> i != chosenIdx }
            selectedRouteIndex = 0
            currentRoute = fetched
            voiceCoach.resetForNewRoute()

            val loc = latestUserLocation
            if (loc != null) {
                val speed = if (loc.hasSpeed()) loc.speed else null
                val progress = InAppNavigationEngine.computeProgress(
                    route = fetched,
                    currentLat = loc.latitude,
                    currentLon = loc.longitude,
                    currentSpeedMps = speed,
                    geofenceRadiusMeters = radiusMeters
                )
                renderProgress(fetched, progress, speed)
                updateMapOverlays(progress)
                if (isCameraFollowing && !isOverviewMode) {
                    moveFollowCamera(loc.latitude, loc.longitude, progress.activeBearingDegrees, animate = true)
                }
            } else {
                renderUpcomingSteps(fetched.steps)
                updateMapOverlays()
            }
        }
    }

    private fun renderProgress(
        route: NavRoute,
        progress: NavProgressState,
        speedMps: Float?
    ) {
        lastProgressState = progress
        val instruction = InAppNavigationEngine.formatInstruction(
            context = this,
            step = progress.upcomingStep,
            destinationTitle = destLabel
        )
        binding.ivManeuverIcon.setImageResource(InAppNavigationEngine.iconResFor(progress.upcomingStep.iconType))
        binding.tvManeuverDistance.text = if (progress.hasArrived) {
            getString(R.string.nav_arrived_status)
        } else {
            DistanceFormatter.formatCompactDistance(this, progress.distanceToNextTurnMeters)
        }
        binding.tvManeuverInstruction.text = instruction

        val targetRouteProgress = (progress.progressFraction * 100f).roundToInt().coerceIn(0, 100)
        if (binding.progressNavRoute.progress != targetRouteProgress) {
            binding.progressNavRoute.setProgressCompat(targetRouteProgress, true)
        }

        if (route.isOfflineDirectFallback) {
            binding.tvNavRouteModeBadge.setBackgroundResource(R.drawable.bg_badge_amber)
            binding.tvNavRouteModeBadge.setTextColor(ContextCompat.getColor(this, R.color.uber_amber_ink))
            binding.tvNavRouteModeBadge.setText(R.string.nav_mode_offline_direct)
        } else {
            binding.tvNavRouteModeBadge.setBackgroundResource(R.drawable.bg_nav_cockpit_inner_pill)
            binding.tvNavRouteModeBadge.setTextColor(Color.WHITE)
            binding.tvNavRouteModeBadge.setText(R.string.nav_mode_road)
        }

        val nextStep = progress.followingStep?.takeUnless { progress.hasArrived }
        val showNextStep = nextStep != null
        val wasNextStepVisible = binding.layoutNextStepStrip.visibility == View.VISIBLE
        if (wasNextStepVisible != showNextStep) {
            TransitionHelper.animateLayoutChange(binding.cardManeuverHud, 180L)
        }
        if (nextStep != null) {
            binding.layoutNextStepStrip.visibility = View.VISIBLE
            binding.ivNextStepIcon.setImageResource(InAppNavigationEngine.iconResFor(nextStep.iconType))
            val nextText = InAppNavigationEngine.formatInstruction(this, nextStep, destLabel)
            binding.tvNextStepInstruction.text = getString(R.string.nav_then_prefix, nextText)
        } else {
            binding.layoutNextStepStrip.visibility = View.GONE
        }

        renderLaneGuidance(progress.upcomingStep.lanes)

        binding.tvNavEtaDuration.text = NavigationAssistCalculator.formatEtaCompact(
            context = this,
            etaSeconds = progress.remainingDurationSeconds,
            isLiveSpeed = progress.isLiveSpeedEta
        )
        binding.tvNavRemainingDist.text = getString(
            R.string.nav_remaining_dist_parens,
            DistanceFormatter.formatCompactDistance(this, progress.remainingDistanceMeters)
        )

        val arrivalMs = System.currentTimeMillis() + progress.remainingDurationSeconds * 1000L
        val clock = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(arrivalMs))
        binding.tvNavArrivalClock.text = clock

        val kmh = ((speedMps ?: 0f).coerceAtLeast(0f) * 3.6f).roundToInt()
        binding.tvNavSpeed.text = getString(R.string.nav_speed_kmh, kmh)
        binding.tvNavSpeed.setTextColor(ContextCompat.getColor(this, R.color.uber_blue))
        evaluateProximityAlertBanner()

        val remainingSteps = route.steps.dropWhile { it.index < progress.upcomingStep.index }
            .ifEmpty { listOf(progress.upcomingStep) }
        renderUpcomingSteps(remainingSteps)

        voiceCoach.maybeAnnounceProgress(
            step = progress.upcomingStep,
            distanceToTurnMeters = progress.distanceToNextTurnMeters,
            hasArrived = progress.hasArrived,
            spokenInstruction = instruction
        )
    }

    private fun renderUpcomingSteps(remainingSteps: List<com.example.util.NavStep>) {
        stepsAdapter.submitSteps(remainingSteps, destLabel)
        if (remainingSteps.isEmpty()) {
            binding.tvNavStepsHeader.setText(R.string.nav_steps_empty)
            binding.ivNavStepsChevron.visibility = View.GONE
            binding.rvNavSteps.visibility = View.GONE
            isStepsDrawerExpanded = false
            binding.ivNavStepsChevron.rotation = 0f
        } else {
            binding.tvNavStepsHeader.text =
                getString(R.string.nav_steps_header, remainingSteps.size)
            binding.ivNavStepsChevron.visibility = View.VISIBLE
            val lp = binding.rvNavSteps.layoutParams
            val maxDrawerHeight = (156f * resources.displayMetrics.density).toInt()
            val targetH = if (remainingSteps.size > 3) maxDrawerHeight else ViewGroup.LayoutParams.WRAP_CONTENT
            if (lp.height != targetH) {
                lp.height = targetH
                binding.rvNavSteps.layoutParams = lp
            }
        }
    }

    private fun renderWaitingGpsState() {
        binding.tvManeuverDistance.text = "--"
        binding.tvManeuverInstruction.setText(R.string.nav_assist_waiting_gps)
        binding.tvNavEtaDuration.text = "--"
        binding.tvNavRemainingDist.text = "--"
        binding.tvNavArrivalClock.text = "--"
        binding.tvNavSpeed.text = getString(R.string.nav_speed_kmh, 0)
        renderUpcomingSteps(currentRoute?.steps.orEmpty())
    }

    private fun updateMapOverlays(
        progress: NavProgressState? = null,
        forceRefresh: Boolean = false
    ) {
        if (isDestroyed || isFinishing) return
        val style = navMap?.style ?: return
        if (!style.isFullyLoaded) return

        val isDark = OpenFreeMapStyles.getSavedStyle(this).isDark

        val geofenceKey = "$destLat:$destLon:$radiusMeters:$isDark"
        if (forceRefresh || geofenceKey != lastOverlayGeofenceKey) {
            lastOverlayGeofenceKey = geofenceKey
            val circleFeature = MapStyleHelper.createGeodesicCircleFeature(
                lat = destLat,
                lon = destLon,
                radiusMeters = radiusMeters
            )
            MapStyleHelper.ensureGeofenceCircleLayers(
                style = style,
                sourceId = NAV_GEOFENCE_SOURCE_ID,
                fillLayerId = NAV_GEOFENCE_FILL_ID,
                lineLayerId = NAV_GEOFENCE_LINE_ID,
                features = FeatureCollection.fromFeature(circleFeature),
                isDark = isDark
            )
        }

        val altKey = "$isDark:${alternativeRoutes.size}:${alternativeRoutes.joinToString("|") { "${it.routeIndex}:${it.points.size}" }}"
        if (forceRefresh || altKey != lastOverlayAltKey) {
            lastOverlayAltKey = altKey
            val altLines = alternativeRoutes.map { r ->
                r.points.map { Point.fromLngLat(it.longitude, it.latitude) }
            }
            MapStyleHelper.ensureAlternativeRoutesLayer(
                style = style,
                sourceId = NAV_ALT_ROUTES_SOURCE_ID,
                lineLayerId = NAV_ALT_ROUTES_LINE_ID,
                alternativePolylines = altLines,
                belowLayerId = NAV_DEST_HALO_ID,
                isDark = isDark
            )
        }

        val route = currentRoute
        val rawPoints = (progress?.remainingRoutePoints ?: route?.points).orEmpty()
        val firstPt = rawPoints.firstOrNull()
        val routeKey = "$isDark:${route?.isOfflineDirectFallback}:${rawPoints.size}:" +
            "${firstPt?.let { ((it.latitude * 10000).toInt()) } ?: 0}:" +
            "${firstPt?.let { ((it.longitude * 10000).toInt()) } ?: 0}"
        if (forceRefresh || routeKey != lastOverlayRouteKey) {
            lastOverlayRouteKey = routeKey
            val points = rawPoints.map { Point.fromLngLat(it.longitude, it.latitude) }
            MapStyleHelper.ensureNavigationPolylineLayers(
                style = style,
                sourceId = NAV_ROUTE_SOURCE_ID,
                casingLayerId = NAV_ROUTE_CASING_ID,
                lineLayerId = NAV_ROUTE_LINE_ID,
                points = points,
                isDashed = route?.isOfflineDirectFallback ?: true,
                visible = points.size >= 2,
                belowLayerId = NAV_DEST_HALO_ID,
                isDark = isDark
            )
        }

        val wpKey = "$isDark:${waypoints.joinToString("|") { "${it.latitude}:${it.longitude}:${it.label}" }}"
        if (forceRefresh || wpKey != lastOverlayWaypointsKey) {
            lastOverlayWaypointsKey = wpKey
            MapStyleHelper.ensureWaypointMarkersLayer(
                context = this,
                style = style,
                sourceId = NAV_WAYPOINTS_SOURCE_ID,
                symbolLayerId = NAV_WAYPOINTS_SYMBOL_ID,
                waypoints = waypoints,
                isDark = isDark
            )
        }

        val destPin = linkedAlarm ?: GeoAlarmEntity(
            id = 1L,
            title = destLabel.ifBlank { getString(R.string.nav_title) },
            address = "",
            latitude = destLat,
            longitude = destLon,
            radiusMeters = radiusMeters,
            isActive = true,
            favoriteCategory = FavoriteCategory.NONE
        )
        val destKey = "$isDark:${destPin.id}:${destPin.title}:${destPin.latitude}:${destPin.longitude}:" +
            "${destPin.isActive}:${destPin.favoriteCategory}:${destPin.customIconKey}"
        if (forceRefresh || destKey != lastOverlayDestKey) {
            lastOverlayDestKey = destKey
            MapStyleHelper.ensureSavedPlaceMarkersLayer(
                context = this,
                style = style,
                sourceId = NAV_DEST_SOURCE_ID,
                haloLayerId = NAV_DEST_HALO_ID,
                symbolLayerId = NAV_DEST_SYMBOL_ID,
                favorites = listOf(destPin),
                isDark = isDark
            )
        }

        val alertsKey = "$isDark:${activeRoadAlerts.joinToString("|") { "${it.id}:${it.type}:${it.expiresAt}" }}"
        if (forceRefresh || alertsKey != lastOverlayAlertsKey) {
            lastOverlayAlertsKey = alertsKey
            MapStyleHelper.ensureRoadAlertsLayer(
                context = this,
                style = style,
                sourceId = NAV_ALERTS_SOURCE_ID,
                symbolLayerId = NAV_ALERTS_SYMBOL_ID,
                alerts = activeRoadAlerts,
                isDark = isDark
            )
        }
    }

    private fun renderLaneGuidance(lanes: List<NavLaneHint>) {
        if (lanes.isEmpty()) {
            binding.layoutLaneGuidance.visibility = View.GONE
            return
        }
        binding.layoutLaneGuidance.visibility = View.VISIBLE
        val row = binding.layoutLaneIconsRow
        row.removeAllViews()
        val density = resources.displayMetrics.density
        val iconSize = (20f * density).toInt()
        val gap = (6f * density).toInt()
        val activeTint = Color.WHITE
        val dimTint = ContextCompat.getColor(this, R.color.nav_cockpit_text_muted)

        lanes.take(6).forEach { lane ->
            val iconRes = when (lane.direction) {
                LaneDirection.LEFT -> R.drawable.ic_turn_left
                LaneDirection.SLIGHT_LEFT -> R.drawable.ic_turn_slight_left
                LaneDirection.STRAIGHT -> R.drawable.ic_turn_straight
                LaneDirection.SLIGHT_RIGHT -> R.drawable.ic_turn_slight_right
                LaneDirection.RIGHT -> R.drawable.ic_turn_right
                LaneDirection.UTURN -> R.drawable.ic_turn_uturn
            }
            val iv = ImageView(this).apply {
                setImageResource(iconRes)
                setColorFilter(if (lane.valid) activeTint else dimTint)
                alpha = if (lane.valid) 1f else 0.36f
                contentDescription = null
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                    marginEnd = gap
                }
            }
            row.addView(iv)
        }
    }

    private fun evaluateProximityAlertBanner() {
        val loc = latestUserLocation ?: run {
            binding.cardNavAlertBanner.visibility = View.GONE
            return
        }
        val match = activeRoadAlerts.mapNotNull { alert ->
            val dist = NavigationAssistCalculator.computeDistanceAndBearing(
                loc.latitude, loc.longitude, alert.latitude, alert.longitude
            ).first
            if (dist <= 350f && alert.id != dismissedBannerAlertId) alert to dist else null
        }.minByOrNull { it.second }

        if (match == null) {
            binding.cardNavAlertBanner.visibility = View.GONE
            return
        }

        val (alert, distMeters) = match
        val (typeLabelRes, iconRes, tintColorRes) = alertVisualSpec(alert.type)
        val typeLabel = getString(typeLabelRes)
        val distStr = DistanceFormatter.formatCompactDistance(this, distMeters)

        binding.ivNavAlertBannerIcon.setImageResource(iconRes)
        binding.ivNavAlertBannerIcon.setColorFilter(ContextCompat.getColor(this, tintColorRes))
        binding.tvNavAlertBannerText.text = getString(R.string.alert_nearby_banner, typeLabel, distStr)
        binding.cardNavAlertBanner.visibility = View.VISIBLE

        if (!announcedAlertIds.contains(alert.id)) {
            announcedAlertIds.add(alert.id)
            voiceCoach.speakAlert(getString(R.string.alert_voice_warning, typeLabel, distStr))
        }
    }

    private fun alertVisualSpec(type: RoadAlertType): Triple<Int, Int, Int> = when (type) {
        RoadAlertType.TRAFFIC -> Triple(R.string.alert_type_traffic, R.drawable.ic_traffic, R.color.uber_amber_ink)
        RoadAlertType.POLICE -> Triple(R.string.alert_type_police, R.drawable.ic_shield_police, R.color.uber_blue)
        RoadAlertType.ACCIDENT -> Triple(R.string.alert_type_accident, R.drawable.ic_warning_amber, R.color.uber_red)
        RoadAlertType.ROADWORK -> Triple(R.string.alert_type_roadwork, R.drawable.ic_construction, R.color.uber_amber_ink)
        RoadAlertType.HAZARD -> Triple(R.string.alert_type_hazard, R.drawable.ic_warning_amber, R.color.uber_red)
    }

    private fun showReportRoadAlertDialog() {
        val types = RoadAlertType.entries.toTypedArray()
        val labels = types.map { getString(alertVisualSpec(it).first) }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.report_dialog_title)
            .setItems(labels) { _, which ->
                val chosen = types.getOrElse(which) { RoadAlertType.HAZARD }
                val loc = latestUserLocation
                val cam = navMap?.cameraPosition?.target
                val lat = loc?.latitude ?: cam?.latitude ?: destLat
                val lon = loc?.longitude ?: cam?.longitude ?: destLon
                lifecycleScope.launch {
                    val newId = repository.reportRoadAlert(chosen, lat, lon)
                    announcedAlertIds.add(newId)
                    Toast.makeText(
                        this@InAppNavigationActivity,
                        getString(R.string.report_saved_toast, getString(alertVisualSpec(chosen).first)),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun toggleOverviewMode() {
        val map = navMap ?: return
        isOverviewMode = !isOverviewMode
        if (!isOverviewMode) {
            isCameraFollowing = true
            renderOverviewButton()
            renderRecenterButton()
            val loc = latestUserLocation
            if (loc != null) {
                val bearing = if (loc.hasBearing() && loc.speed >= 0.8f) loc.bearing else 0f
                moveFollowCamera(loc.latitude, loc.longitude, bearing, animate = true)
            }
            return
        }
        isCameraFollowing = false
        renderOverviewButton()
        renderRecenterButton()
        val pts = buildList {
            currentRoute?.points?.takeIf { it.isNotEmpty() }?.let { addAll(it) }
                ?: run {
                    latestUserLocation?.let { add(NavPoint(it.latitude, it.longitude)) }
                    waypoints.forEach { add(NavPoint(it.latitude, it.longitude)) }
                    add(NavPoint(destLat, destLon))
                }
        }
        val density = resources.displayMetrics.density
        MapStyleHelper.fitCameraToPoints(
            map = map,
            points = pts,
            paddingLeft = (64f * density).toInt(),
            paddingTop = sysTopInset + (160f * density).toInt(),
            paddingRight = (64f * density).toInt(),
            paddingBottom = sysBottomInset + (200f * density).toInt(),
            animate = true
        )
    }

    private fun renderOverviewButton() {
        val tintRes = if (isOverviewMode) R.color.uber_amber_ink else R.color.uber_blue
        val tint = ContextCompat.getColor(this, tintRes)
        binding.ivNavOverviewIcon.setColorFilter(tint)
        binding.tvNavOverviewLabel.setText(
            if (isOverviewMode) R.string.nav_follow_route else R.string.nav_overview_route
        )
        binding.tvNavOverviewLabel.setTextColor(
            ContextCompat.getColor(this, if (isOverviewMode) R.color.uber_amber_ink else R.color.text_primary)
        )
    }

    private fun shareLiveEta() {
        val progress = lastProgressState
        val remainingDist = progress?.remainingDistanceMeters ?: run {
            val loc = latestUserLocation
            if (loc != null) {
                NavigationAssistCalculator.computeDistanceAndBearing(
                    loc.latitude, loc.longitude, destLat, destLon
                ).first
            } else {
                currentRoute?.totalDistanceMeters?.toFloat() ?: 0f
            }
        }
        val etaStr = binding.tvNavEtaDuration.text?.toString()?.takeIf { it != "--" }
            ?: getString(R.string.nav_assist_eta_unknown)
        val clockStr = binding.tvNavArrivalClock.text?.toString()?.takeIf { it != "--" } ?: "--"
        val shareText = ShareTripHelper.buildLiveEtaShareText(
            context = this,
            destinationTitle = destLabel.ifBlank { getString(R.string.nav_title) },
            destLatitude = destLat,
            destLongitude = destLon,
            remainingDistanceMeters = remainingDist,
            etaText = etaStr,
            arrivalClockText = clockStr
        )
        ShareTripHelper.launchShareSheet(
            context = this,
            text = shareText,
            chooserTitle = getString(R.string.share_chooser_title)
        )
    }

    private fun moveFollowCamera(lat: Double, lon: Double, bearing: Float, animate: Boolean) {
        val map = navMap ?: return
        val density = resources.displayMetrics.density
        val topPad = sysTopInset.toDouble() + (132f * density)
        val bottomPad = sysBottomInset.toDouble() + (168f * density)
        val tilt = if (OpenFreeMapStyles.is3dBuildingsEnabled(this)) 48.0 else 36.0
        val pos = CameraPosition.Builder()
            .target(LatLng(lat, lon))
            .zoom(17.2)
            .bearing(bearing.toDouble())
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

    private fun renderVoiceToggle() {
        binding.btnToggleVoice.setBackgroundResource(R.drawable.bg_circle_glass_outline)
        if (voiceCoach.isMuted) {
            binding.btnToggleVoice.alpha = 0.72f
            binding.ivNavVoiceIcon.setImageResource(R.drawable.ic_volume_off)
            binding.ivNavVoiceIcon.setColorFilter(ContextCompat.getColor(this, R.color.text_secondary))
        } else {
            binding.btnToggleVoice.alpha = 1f
            binding.ivNavVoiceIcon.setImageResource(R.drawable.ic_volume_on)
            binding.ivNavVoiceIcon.setColorFilter(ContextCompat.getColor(this, R.color.text_primary))
        }
    }

    private fun renderProfileToggle() {
        when (travelProfile) {
            TravelProfile.DRIVING -> {
                binding.ivNavProfileIcon.setImageResource(R.drawable.ic_directions_car)
                binding.tvNavProfileLabel.setText(R.string.nav_profile_driving)
            }
            TravelProfile.CYCLING -> {
                binding.ivNavProfileIcon.setImageResource(R.drawable.ic_directions_bike)
                binding.tvNavProfileLabel.setText(R.string.nav_profile_cycling)
            }
            TravelProfile.WALKING -> {
                binding.ivNavProfileIcon.setImageResource(R.drawable.ic_directions_walk)
                binding.tvNavProfileLabel.setText(R.string.nav_profile_walking)
            }
        }
    }

    private fun renderRecenterButton() {
        val showRecenter = !isCameraFollowing
        val nextVis = if (showRecenter) View.VISIBLE else View.GONE
        if (binding.btnRecenterNav.visibility != nextVis) {
            TransitionHelper.animateLayoutChange(binding.navRoot, 160L)
        }
        binding.btnRecenterNav.visibility = nextVis
        if (showRecenter) {
            binding.btnRecenterNav.setBackgroundResource(R.drawable.glass_pill_fallback)
            binding.tvRecenterLabel.visibility = View.VISIBLE
            val accentBlue = ContextCompat.getColor(this, R.color.uber_blue)
            binding.tvRecenterLabel.setTextColor(accentBlue)
            binding.ivRecenterNav.setColorFilter(accentBlue)
        }
    }

    private fun renderWakeStatusBadge() {
        val alarm = linkedAlarm
        val isArmed = alarm?.isActive == true
        val effectiveRadius = alarm?.radiusMeters ?: radiusMeters
        binding.btnNavWakeAlarmToggle.isClickable = true
        binding.btnNavWakeAlarmToggle.isFocusable = true
        if (isArmed) {
            binding.btnNavWakeAlarmToggle.setBackgroundResource(R.drawable.bg_pill_mint_solid)
            val inkOnGreen = ContextCompat.getColor(this, R.color.text_on_accent)
            binding.ivNavWakeBell.setColorFilter(inkOnGreen)
            binding.tvNavWakeStatus.setTextColor(inkOnGreen)
            binding.tvNavWakeStatus.text = getString(R.string.nav_alarm_armed_radius, effectiveRadius)
        } else {
            binding.btnNavWakeAlarmToggle.setBackgroundResource(R.drawable.bg_luxury_glass_pill)
            val textPrimary = ContextCompat.getColor(this, R.color.text_primary)
            binding.ivNavWakeBell.setColorFilter(textPrimary)
            binding.tvNavWakeStatus.setTextColor(textPrimary)
            binding.tvNavWakeStatus.text = getString(R.string.nav_alarm_off_radius, effectiveRadius)
        }
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED || ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    override fun onStart() {
        super.onStart()
        binding.navMapView.onStart()
    }

    override fun onResume() {
        super.onResume()
        binding.navMapView.onResume()
        val savedStyle = OpenFreeMapStyles.getSavedStyle(this)
        val saved3d = OpenFreeMapStyles.is3dBuildingsEnabled(this)
        ThemeManager.applySystemBarIcons(
            activity = this,
            isLightBackground = !savedStyle.isDark,
            isLightNavBar = !ThemeManager.isNightModeActive(this)
        )
        setupHudAppearance()
        val map = navMap
        val currentStyle = map?.style
        if (map != null && currentStyle != null && currentStyle.isFullyLoaded) {
            when {
                loadedMapStyle != savedStyle -> applyNavMapStyle(savedStyle, saved3d)
                loaded3dBuildings != saved3d -> {
                    loaded3dBuildings = saved3d
                    MapStyleHelper.applyGoogleNavigationStyling(
                        style = currentStyle,
                        mode = savedStyle,
                        enable3dBuildings = saved3d
                    )
                    updateMapOverlays(lastProgressState)
                }
            }
        }
        startLiveLocationUpdates()
        if (!GpsEnforcementHelper.isGpsProviderEnabled(this)) {
            showGpsEnablePromptIfNeeded(mandatory = false)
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

    override fun onPause() {
        stopLiveLocationUpdates()
        binding.navMapView.onPause()
        super.onPause()
    }

    override fun onStop() {
        binding.navMapView.onStop()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        binding.navMapView.onSaveInstanceState(outState)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        binding.navMapView.onLowMemory()
    }

    override fun onDestroy() {
        routeFetchJob?.cancel()
        stopLiveLocationUpdates()
        voiceCoach.shutdown()
        MapStyleHelper.disableLocationComponentSafely(this, navMap)
        binding.navMapView.onDestroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_DEST_LAT = "extra_dest_lat"
        const val EXTRA_DEST_LON = "extra_dest_lon"
        const val EXTRA_DEST_LABEL = "extra_dest_label"
        const val EXTRA_ALARM_ID = "extra_alarm_id"
        const val EXTRA_RADIUS_METERS = "extra_radius_meters"
        const val EXTRA_TRAVEL_PROFILE = "extra_travel_profile"
        const val EXTRA_SELECTED_ROUTE_INDEX = "extra_selected_route_index"
        const val EXTRA_WAYPOINT_LATS = "extra_waypoint_lats"
        const val EXTRA_WAYPOINT_LONS = "extra_waypoint_lons"
        const val EXTRA_WAYPOINT_LABELS = "extra_waypoint_labels"

        private const val REROUTE_COOLDOWN_MS = 12_000L
        private const val MIN_NAV_UI_UPDATE_MS = 800L
        private const val NAV_GEOFENCE_SOURCE_ID = "pinwake-nav-geofence-source"
        private const val NAV_GEOFENCE_FILL_ID = "pinwake-nav-geofence-fill"
        private const val NAV_GEOFENCE_LINE_ID = "pinwake-nav-geofence-line"
        private const val NAV_ROUTE_SOURCE_ID = "pinwake-nav-route-source"
        private const val NAV_ROUTE_CASING_ID = "pinwake-nav-route-casing"
        private const val NAV_ROUTE_LINE_ID = "pinwake-nav-route-line"
        private const val NAV_ALT_ROUTES_SOURCE_ID = "pinwake-nav-alt-routes-source"
        private const val NAV_ALT_ROUTES_LINE_ID = "pinwake-nav-alt-routes-line"
        private const val NAV_WAYPOINTS_SOURCE_ID = "pinwake-nav-waypoints-source"
        private const val NAV_WAYPOINTS_SYMBOL_ID = "pinwake-nav-waypoints-symbol"
        private const val NAV_DEST_SOURCE_ID = "pinwake-nav-dest-source"
        private const val NAV_DEST_HALO_ID = "pinwake-nav-dest-halo"
        private const val NAV_DEST_SYMBOL_ID = "pinwake-nav-dest-symbol"
        private const val NAV_ALERTS_SOURCE_ID = "pinwake-nav-alerts-source"
        private const val NAV_ALERTS_SYMBOL_ID = "pinwake-nav-alerts-symbol"
    }
}
