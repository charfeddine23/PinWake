package com.example.ui.map

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.speech.RecognizerIntent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.EditText
import android.widget.LinearLayout
import com.example.PinWakeApplication
import com.example.R
import com.example.data.local.entity.FavoriteCategory
import com.example.databinding.ActivityMapPickerBinding
import com.example.service.PinWakeService
import com.example.ui.common.SmartRadiusPickerController
import com.example.ui.common.TripAlertSelection
import com.example.ui.common.TripAlertSettingsSheet
import com.example.util.CircleAlarmPreferences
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
import com.example.util.ShareTripHelper
import com.example.util.ThemeManager
import com.example.util.TransitionHelper
import com.example.util.liquidglass.LiquidGlassHelper
import com.example.util.liquidglass.LiquidGlassSettings
import com.example.util.liquidglass.LiquidGlassSpec
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
import java.util.Locale

class MapPickerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMapPickerBinding
    private val viewModel: MapPickerViewModel by viewModels {
        MapPickerViewModel.Factory((application as PinWakeApplication).container.repository)
    }

    private lateinit var searchAdapter: SearchResultAdapter
    private var mapLibreMap: MapLibreMap? = null
    private var locationManager: LocationManager? = null
    private var activeSingleFixHandle: GpsEnforcementHelper.SingleFixHandle? = null
    private var navAssistLocationListener: LocationListener? = null
    private var navAssistIntervalMs: Long = -1L
    private var latestUserLocation: Location? = null
    private var isResumedForNavAssist: Boolean = false

    private var userEditedTitle = false
    private var isProgrammaticTitleUpdate = false
    private var isProgrammaticSearchUpdate = false
    private var isSyncing3dSwitch = false
    private var isSyncingAutoDayNightSwitch = false
    private var isSyncingVibrateSwitch = false
    private var isPinLifted = false
    private var lockedGeocodeCoord: Pair<Double, Double>? = null
    private var pendingCameraTarget: Triple<Double, Double, Double>? = null
    private var pendingNavigateSelection: Triple<String, String, TripAlertSelection>? = null
    private var pendingPostNotifyFinish: (() -> Unit)? = null
    private var pendingSaveActivate: Boolean = false
    private var pendingRingtoneCallback: ((uri: String?, title: String) -> Unit)? = null
    private var currentLat: Double = 25.2048
    private var currentLon: Double = 55.2708
    private lateinit var radiusController: SmartRadiusPickerController
    private var isStepTwoDetailsOpen = false
    private var isExistingEditMode = false
    private var isPickStopMode = false
    private var isGpsDialogShowing = false
    private var pendingCenterAfterGps = false
    private var pendingNavigationAfterGps: (() -> Unit)? = null
    private val safeLocationEngine by lazy { SafeMapLocationEngine(this) }
    private var lastCameraAssistUpdateMs = 0L

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        val pending = pendingPostNotifyFinish
        pendingPostNotifyFinish = null
        pending?.invoke()
    }

    private val voiceSearchLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val spoken = result.data
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()
            ?.trim()
            .orEmpty()
        if (spoken.isNotBlank()) {
            binding.etSearchPlace.setText(spoken)
            binding.etSearchPlace.setSelection(spoken.length)
        }
    }

    private val ringtonePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = pendingRingtoneCallback
        pendingRingtoneCallback = null
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val pickedUri = result.data?.let {
            IntentCompat.getParcelableExtra(it, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
        }
        val defaultUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        if (pickedUri == null || pickedUri == defaultUri) {
            if (callback != null) {
                callback(null, getString(R.string.ringtone_default_alarm))
            } else {
                viewModel.updateRingtone(uri = null, title = null)
            }
        } else {
            val resolvedTitle = runCatching {
                RingtoneManager.getRingtone(this, pickedUri)?.getTitle(this)
            }.getOrNull()
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: pickedUri.lastPathSegment
                ?: getString(R.string.ringtone_default_alarm)
            val cleanTitle = resolvedTitle.take(80)
            if (callback != null) {
                callback(pickedUri.toString(), cleanTitle)
            } else {
                viewModel.updateRingtone(
                    uri = pickedUri.toString(),
                    title = cleanTitle
                )
            }
        }
    }

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results.values.any { it }
        if (pendingSaveActivate) {
            pendingSaveActivate = false
            if (!granted) {
                Toast.makeText(this, R.string.perm_location_needed_to_arm, Toast.LENGTH_LONG).show()
            }
            submitMapAlarm(activateNow = granted)
            return@registerForActivityResult
        }
        val pendingNav = pendingNavigateSelection
        pendingNavigateSelection = null
        if (pendingNav != null) {
            val (title, fallbackAddress, selection) = pendingNav
            commitPickerNavigateSelection(
                finalTitle = title,
                fallbackAddress = fallbackAddress,
                selection = selection.copy(alertEnabled = selection.alertEnabled && granted)
            )
            if (!granted && selection.alertEnabled) {
                Toast.makeText(this, R.string.perm_location_needed_to_arm, Toast.LENGTH_LONG).show()
            }
            return@registerForActivityResult
        }
        if (granted) {
            mapLibreMap?.style?.let { style ->
                if (style.isFullyLoaded) enableLocationComponent(style)
            }
            centerOnCurrentLocation(silentIfUnavailable = false)
            startOrSyncNavAssistLocationUpdates()
            renderPickerNavAssist()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!TransitionHelper.isRobolectric()) {
            MapLibre.getInstance(this)
        }
        enableEdgeToEdge()
        binding = ActivityMapPickerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val initialMapStyle = OpenFreeMapStyles.getSavedStyle(this)
        ThemeManager.applySystemBarIcons(
            activity = this,
            isLightBackground = !initialMapStyle.isDark,
            isLightNavBar = !ThemeManager.isNightModeActive(this)
        )

        binding.mapView.onCreate(savedInstanceState)
        locationManager = getSystemService(LocationManager::class.java)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    binding.cardMapStyleMenu.visibility == View.VISIBLE -> {
                        TransitionHelper.animateLayoutChange(binding.mapRoot, 170L)
                        binding.cardMapStyleMenu.visibility = View.GONE
                    }
                    binding.cardSearchResults.visibility == View.VISIBLE -> {
                        TransitionHelper.animateLayoutChange(binding.mapRoot, 170L)
                        viewModel.clearSearchResults()
                        binding.cardSearchResults.visibility = View.GONE
                        binding.cardPickerNavAssist.visibility = View.VISIBLE
                    }
                    isStepTwoDetailsOpen && !isExistingEditMode -> {
                        setSheetStep(stepTwo = false, animate = true)
                    }
                    else -> TransitionHelper.finishSmooth(this@MapPickerActivity)
                }
            }
        })

        val (fallbackLat, fallbackLon) = GpsEnforcementHelper.resolveFallbackStartCoordinates(this)
        currentLat = fallbackLat
        currentLon = fallbackLon

        applyInsets()
        setupMap()
        setupSearch()
        setupControls()
        observeUiState()

        val alarmId = intent.getLongExtra(EXTRA_ALARM_ID, -1L)
        val categoryName = intent.getStringExtra(EXTRA_DEFAULT_CATEGORY)
        val defaultCategory = runCatching {
            FavoriteCategory.valueOf(categoryName ?: FavoriteCategory.NONE.name)
        }.getOrDefault(FavoriteCategory.NONE)
        val hasSharedCoords = intent.hasExtra(EXTRA_SHARED_LAT) && intent.hasExtra(EXTRA_SHARED_LON)
        val sharedLat = intent.getDoubleExtra(EXTRA_SHARED_LAT, fallbackLat)
        val sharedLon = intent.getDoubleExtra(EXTRA_SHARED_LON, fallbackLon)
        val sharedLabel = intent.getStringExtra(EXTRA_SHARED_LABEL)
        val sharedSearchQuery = intent.getStringExtra(EXTRA_SHARED_SEARCH_QUERY)
        isPickStopMode = intent.getBooleanExtra(EXTRA_PICK_STOP_MODE, false)
        if (isPickStopMode) {
            binding.tvPickerTopTitle.setText(R.string.map_pick_stop_title)
            binding.btnConfirmLocation.setText(R.string.map_confirm_stop)
            binding.tvStep1RadiusChip.visibility = View.GONE
        }

        val overrideTitle = intent.getStringExtra(EXTRA_OVERRIDE_TITLE)?.takeIf { it.isNotBlank() }
        val overrideRadius = if (intent.hasExtra(EXTRA_OVERRIDE_RADIUS)) {
            intent.getIntExtra(EXTRA_OVERRIDE_RADIUS, -1).takeIf { it in 5..20000 }
        } else {
            null
        }
        val overrideCategory = intent.getStringExtra(EXTRA_OVERRIDE_CATEGORY)?.let { raw ->
            runCatching { FavoriteCategory.valueOf(raw) }.getOrNull()
        }
        val overrideVibrate = if (intent.hasExtra(EXTRA_OVERRIDE_VIBRATE)) {
            intent.getBooleanExtra(EXTRA_OVERRIDE_VIBRATE, true)
        } else {
            null
        }
        val hasRingtoneOverride = intent.getBooleanExtra(EXTRA_HAS_OVERRIDE_RINGTONE, false)
        val overrideRingtoneUri = intent.getStringExtra(EXTRA_OVERRIDE_RINGTONE_URI)
        val overrideRingtoneTitle = intent.getStringExtra(EXTRA_OVERRIDE_RINGTONE_TITLE)
        val hasMetadataOverride = intent.getBooleanExtra(EXTRA_HAS_OVERRIDE_METADATA, false)
        val overrideNote = intent.getStringExtra(EXTRA_OVERRIDE_NOTE)
        val overrideListName = intent.getStringExtra(EXTRA_OVERRIDE_LIST_NAME)
        val overrideIconKey = intent.getStringExtra(EXTRA_OVERRIDE_ICON_KEY)

        val lang = LanguageManager.getCurrentLanguageCode(this)
        viewModel.initialize(alarmId, defaultCategory, lang, fallbackLat, fallbackLon) { existing ->
            if (isDestroyed || isFinishing) return@initialize
            when {
                existing != null -> {
                    isExistingEditMode = true
                    setSheetStep(stepTwo = true, animate = false)
                    userEditedTitle = true
                    val targetLat = if (hasSharedCoords) sharedLat else existing.latitude
                    val targetLon = if (hasSharedCoords) sharedLon else existing.longitude
                    lockedGeocodeCoord = if (hasSharedCoords) null else (existing.latitude to existing.longitude)

                    val effectiveTitle = overrideTitle ?: existing.title
                    val effectiveCategory = overrideCategory ?: existing.favoriteCategory
                    val rawRadius = overrideRadius ?: existing.radiusMeters
                    val snappedRadius = SmartRadiusPickerController.clampAndSnap(rawRadius)

                    viewModel.applyDraftOverrides(
                        title = effectiveTitle,
                        radiusMeters = snappedRadius,
                        category = effectiveCategory,
                        vibrateEnabled = overrideVibrate,
                        hasRingtoneOverride = hasRingtoneOverride,
                        ringtoneUri = overrideRingtoneUri,
                        ringtoneTitle = overrideRingtoneTitle,
                        note = overrideNote,
                        customListName = overrideListName,
                        customIconKey = overrideIconKey,
                        hasMetadataOverride = hasMetadataOverride
                    )

                    setTitleProgrammatically(effectiveTitle)
                    radiusController.setRadius(snappedRadius, notify = false)
                    binding.tvStep1RadiusChip.text =
                        DistanceFormatter.formatRadiusSliderValue(this, snappedRadius)
                    binding.btnSaveAlarm.setText(R.string.map_update_alarm)
                    selectCategoryChip(effectiveCategory)
                    moveCameraTo(
                        lat = targetLat,
                        lon = targetLon,
                        zoom = if (snappedRadius <= 100) 17.5 else 16.0,
                        animate = false,
                        triggerReverseGeocode = hasSharedCoords
                    )
                    updateCircleOverlay(targetLat, targetLon, snappedRadius)
                }
                hasSharedCoords -> {
                    setSheetStep(stepTwo = true, animate = false)
                    selectCategoryChip(defaultCategory)
                    if (!sharedLabel.isNullOrBlank()) {
                        userEditedTitle = true
                        setTitleProgrammatically(sharedLabel)
                    }
                    moveCameraTo(
                        lat = sharedLat,
                        lon = sharedLon,
                        zoom = 16.0,
                        animate = false,
                        triggerReverseGeocode = true
                    )
                    Toast.makeText(this, R.string.share_to_pin_loaded, Toast.LENGTH_SHORT).show()
                }
                !sharedSearchQuery.isNullOrBlank() -> {
                    setSheetStep(stepTwo = false, animate = false)
                    selectCategoryChip(defaultCategory)
                    preFillCategoryTitle(defaultCategory)
                    binding.etSearchPlace.setText(sharedSearchQuery)
                    binding.etSearchPlace.setSelection(sharedSearchQuery.length)
                    Toast.makeText(this, R.string.share_to_pin_search, Toast.LENGTH_SHORT).show()
                }
                else -> {
                    setSheetStep(stepTwo = false, animate = false)
                    selectCategoryChip(defaultCategory)
                    preFillCategoryTitle(defaultCategory)
                    centerOnCurrentLocation(silentIfUnavailable = true)
                }
            }
        }
    }

    private fun applyInsets() {
        val headerTopMargin = (10f * resources.displayMetrics.density).toInt()
        val baseSheetBottomMargin = (14f * resources.displayMetrics.density).toInt()

        ViewCompat.setOnApplyWindowInsetsListener(binding.mapRoot) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val headerParams = binding.pickerTopBar.layoutParams as
                androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
            val targetTopMargin = headerTopMargin + sysBars.top
            if (headerParams.topMargin != targetTopMargin) {
                headerParams.topMargin = targetTopMargin
                binding.pickerTopBar.layoutParams = headerParams
            }

            val sheetParams = binding.bottomSheet.layoutParams as
                androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
            val targetBottomMargin = baseSheetBottomMargin + sysBars.bottom
            if (sheetParams.bottomMargin != targetBottomMargin) {
                sheetParams.bottomMargin = targetBottomMargin
                binding.bottomSheet.layoutParams = sheetParams
            }

            val targetScrimHeight = (138f * resources.displayMetrics.density).toInt() + sysBars.top
            val scrimParams = binding.topMapScrim.layoutParams
            if (scrimParams.height != targetScrimHeight) {
                scrimParams.height = targetScrimHeight
                binding.topMapScrim.layoutParams = scrimParams
            }
            insets
        }
    }

    private fun setupMap() {
        val initialStyle = OpenFreeMapStyles.getSavedStyle(this)
        val is3dEnabled = OpenFreeMapStyles.is3dBuildingsEnabled(this)
        syncLayerMenuUi(initialStyle, is3dEnabled)

        if (TransitionHelper.isRobolectric()) return

        binding.mapView.getMapAsync { map ->
            if (isDestroyed || isFinishing) return@getMapAsync
            mapLibreMap = map
            MapStyleHelper.configureHighPrecisionMap(
                context = this,
                mapView = binding.mapView,
                map = map,
                allowGestures = true
            )

            val initialTarget = pendingCameraTarget
            pendingCameraTarget = null
            val (fallbackLat, fallbackLon) = GpsEnforcementHelper.resolveFallbackStartCoordinates(this)
            val startLat = initialTarget?.first ?: fallbackLat
            val startLon = initialTarget?.second ?: fallbackLon
            val startZoom = initialTarget?.third ?: 15.0
            currentLat = startLat
            currentLon = startLon

            val startTilt = if (OpenFreeMapStyles.is3dBuildingsEnabled(this) && startZoom >= 15.0) 32.0 else 0.0
            map.cameraPosition = CameraPosition.Builder()
                .target(LatLng(startLat, startLon))
                .zoom(startZoom)
                .tilt(startTilt)
                .build()

            map.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                    cancelPendingPickerSingleFix()
                    lockedGeocodeCoord = null
                    liftPinUp()
                }
            }

            map.addOnCameraMoveListener {
                val target = map.cameraPosition.target ?: return@addOnCameraMoveListener
                currentLat = target.latitude
                currentLon = target.longitude
                val nowMs = System.currentTimeMillis()
                if (nowMs - lastCameraAssistUpdateMs >= 80L) {
                    lastCameraAssistUpdateMs = nowMs
                    updateCircleOverlay(target.latitude, target.longitude, viewModel.uiState.value.radiusMeters)
                    viewModel.updateCoordinatesImmediate(target.latitude, target.longitude)
                    renderPickerNavAssist()
                }
            }

            map.addOnCameraIdleListener {
                dropPinDown()
                val target = map.cameraPosition.target ?: return@addOnCameraIdleListener
                currentLat = target.latitude
                currentLon = target.longitude
                updateCircleOverlay(target.latitude, target.longitude, viewModel.uiState.value.radiusMeters)
                viewModel.updateCoordinatesImmediate(target.latitude, target.longitude)
                renderPickerNavAssist()
                val locked = lockedGeocodeCoord
                val stillOnLockedSpot = locked != null &&
                    kotlin.math.abs(locked.first - target.latitude) < 0.0002 &&
                    kotlin.math.abs(locked.second - target.longitude) < 0.0002
                if (!stillOnLockedSpot) {
                    lockedGeocodeCoord = null
                    viewModel.onMapCenterSettled(
                        target.latitude,
                        target.longitude,
                        LanguageManager.getCurrentLanguageCode(this@MapPickerActivity)
                    )
                }
            }

            map.addOnMapClickListener { point ->
                if (binding.cardMapStyleMenu.visibility == View.VISIBLE) {
                    binding.cardMapStyleMenu.visibility = View.GONE
                    return@addOnMapClickListener true
                }
                val screenPt = map.projection.toScreenLocation(point)
                val poiHits = map.queryRenderedFeatures(screenPt, POI_SYMBOL_LAYER_ID, "$POI_SYMBOL_LAYER_ID-labels")
                val poiIndex = poiHits.firstOrNull()?.getNumberProperty("poiIndex")?.toInt()
                val poiList = viewModel.uiState.value.poiMarkers
                if (poiIndex != null && poiIndex in poiList.indices) {
                    val chosen = poiList[poiIndex]
                    hideKeyboard()
                    viewModel.selectSearchResult(chosen)
                    if (!userEditedTitle || binding.etAlarmTitle.text.isNullOrBlank()) {
                        setTitleProgrammatically(chosen.shortTitle())
                    }
                    lockedGeocodeCoord = chosen.latitudeDouble() to chosen.longitudeDouble()
                    moveCameraTo(
                        lat = chosen.latitudeDouble(),
                        lon = chosen.longitudeDouble(),
                        zoom = 16.2,
                        animate = true,
                        triggerReverseGeocode = false
                    )
                    return@addOnMapClickListener true
                }
                false
            }

            loadMapStyle(initialStyle)
        }
    }

    private fun loadMapStyle(styleOption: OpenFreeMapStyle) {
        val map = mapLibreMap ?: return
        val existingStyle = map.style
        if (existingStyle != null && existingStyle.isFullyLoaded) {
            applyRuntimeStyleAndOverlays(existingStyle, styleOption)
            return
        }

        map.setStyle(Style.Builder().fromUri(styleOption.styleUrl)) { loadedStyle ->
            if (isDestroyed || isFinishing) return@setStyle
            applyRuntimeStyleAndOverlays(loadedStyle, styleOption)
        }
    }

    private fun applyRuntimeStyleAndOverlays(style: Style, styleOption: OpenFreeMapStyle) {
        val enable3d = OpenFreeMapStyles.is3dBuildingsEnabled(this)
        ThemeManager.applySystemBarIcons(
            activity = this,
            isLightBackground = !styleOption.isDark,
            isLightNavBar = !ThemeManager.isNightModeActive(this)
        )
        MapStyleHelper.applyGoogleNavigationStyling(
            style = style,
            mode = styleOption,
            enable3dBuildings = enable3d
        )

        val circleFeature = MapStyleHelper.createGeodesicCircleFeature(
            lat = currentLat,
            lon = currentLon,
            radiusMeters = viewModel.uiState.value.radiusMeters
        )
        MapStyleHelper.ensureGeofenceCircleLayers(
            style = style,
            sourceId = GEOFENCE_SOURCE_ID,
            fillLayerId = GEOFENCE_FILL_LAYER_ID,
            lineLayerId = GEOFENCE_LINE_LAYER_ID,
            features = FeatureCollection.fromFeature(circleFeature),
            isDark = styleOption.isDark
        )

        val editingId = viewModel.uiState.value.existingAlarm?.id
        MapStyleHelper.ensureSavedPlaceMarkersLayer(
            context = this,
            style = style,
            sourceId = SAVED_PLACES_SOURCE_ID,
            haloLayerId = SAVED_PLACES_HALO_LAYER_ID,
            symbolLayerId = SAVED_PLACES_SYMBOL_LAYER_ID,
            favorites = viewModel.allMapPins.value.filter { it.id != editingId },
            isDark = styleOption.isDark
        )
        renderPoiMarkersOnMap(style, viewModel.uiState.value)

        if (hasLocationPermission()) {
            enableLocationComponent(style)
        }
        renderPickerNavAssist()
    }

    private fun updateCircleOverlay(lat: Double, lon: Double, radiusMeters: Int) {
        val style = mapLibreMap?.style ?: return
        if (!style.isFullyLoaded) return
        val feature = MapStyleHelper.createGeodesicCircleFeature(lat, lon, radiusMeters)
        MapStyleHelper.ensureGeofenceCircleLayers(
            style = style,
            sourceId = GEOFENCE_SOURCE_ID,
            fillLayerId = GEOFENCE_FILL_LAYER_ID,
            lineLayerId = GEOFENCE_LINE_LAYER_ID,
            features = FeatureCollection.fromFeature(feature),
            isDark = OpenFreeMapStyles.getSavedStyle(this).isDark
        )
    }

    private fun liftPinUp() {
        if (isPinLifted) return
        isPinLifted = true
        val liftPx = -18f * resources.displayMetrics.density

        binding.layoutCrosshairContainer.animate().cancel()
        binding.layoutCrosshairContainer.animate()
            .translationY(liftPx)
            .scaleX(1.1f)
            .scaleY(1.1f)
            .setDuration(180L)
            .setInterpolator(DecelerateInterpolator())
            .start()

        binding.viewPinShadow.animate().cancel()
        binding.viewPinShadow.animate()
            .scaleX(0.75f)
            .scaleY(0.75f)
            .alpha(0.55f)
            .setDuration(180L)
            .start()
    }

    private fun dropPinDown() {
        if (!isPinLifted) return
        isPinLifted = false

        binding.layoutCrosshairContainer.animate().cancel()
        binding.layoutCrosshairContainer.animate()
            .translationY(0f)
            .scaleX(1.0f)
            .scaleY(1.0f)
            .setDuration(300L)
            .setInterpolator(OvershootInterpolator(1.7f))
            .start()

        binding.viewPinShadow.animate().cancel()
        binding.viewPinShadow.animate()
            .scaleX(1.0f)
            .scaleY(1.0f)
            .alpha(1.0f)
            .setDuration(240L)
            .start()
    }

    private fun setSearchTextProgrammatically(text: String) {
        isProgrammaticSearchUpdate = true
        binding.etSearchPlace.setText(text)
        binding.etSearchPlace.setSelection(text.length)
        isProgrammaticSearchUpdate = false
    }

    private fun setupSearch() {
        searchAdapter = SearchResultAdapter { place ->
            hideKeyboard()
            viewModel.clearSearchResults()
            viewModel.selectSearchResult(place)
            setSearchTextProgrammatically(place.shortTitle())
            binding.cardSearchResults.visibility = View.GONE
            binding.cardPickerNavAssist.visibility = View.VISIBLE
            if (!userEditedTitle || binding.etAlarmTitle.text.isNullOrBlank()) {
                setTitleProgrammatically(place.shortTitle())
            }
            lockedGeocodeCoord = place.latitudeDouble() to place.longitudeDouble()
            moveCameraTo(
                lat = place.latitudeDouble(),
                lon = place.longitudeDouble(),
                zoom = 16.0,
                animate = true,
                triggerReverseGeocode = false
            )
        }

        binding.rvSearchResults.apply {
            layoutManager = LinearLayoutManager(this@MapPickerActivity)
            adapter = searchAdapter
        }

        binding.etSearchPlace.doAfterTextChanged { editable ->
            val query = editable?.toString() ?: ""
            binding.btnClearSearch.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
            if (isProgrammaticSearchUpdate) return@doAfterTextChanged
            viewModel.onSearchQueryChanged(
                query = query,
                languageCode = LanguageManager.getCurrentLanguageCode(this),
                referenceLat = currentLat,
                referenceLon = currentLon
            )
        }

        binding.etSearchPlace.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard()
                true
            } else {
                false
            }
        }

        binding.btnClearSearch.setOnClickListener {
            setSearchTextProgrammatically("")
            viewModel.clearSearchResults()
            binding.cardSearchResults.visibility = View.GONE
            binding.cardPickerNavAssist.visibility = View.VISIBLE
        }

        binding.btnSearchMic.setOnClickListener {
            launchVoiceSearch()
        }

        setupPoiFilterChips()
    }

    private fun setupControls() {
        binding.btnMapBack.setOnClickListener {
            if (isStepTwoDetailsOpen && !isExistingEditMode) {
                setSheetStep(stepTwo = false, animate = true)
            } else {
                TransitionHelper.finishSmooth(this)
            }
        }

        listOf(
            binding.btnMapBack,
            binding.fabMapStyle,
            binding.fabMyLocation,
            binding.btnPickerToggleRoute,
            binding.btnPickerNavigate,
            binding.btnSharePin,
            binding.rowAlarmRingtone,
            binding.btnConfirmLocation,
            binding.btnSaveFavoriteOnly,
            binding.btnSaveAlarm,
            binding.btnSearchMic
        ).forEach { TransitionHelper.attachLuxuryPressFeedback(it) }

        binding.btnConfirmLocation.setOnClickListener {
            if (isPickStopMode) {
                val st = viewModel.uiState.value
                val stopLabel = st.suggestedTitle.ifBlank {
                    st.resolvedAddress.ifBlank {
                        String.format(Locale.US, "%.4f, %.4f", currentLat, currentLon)
                    }
                }
                val resultIntent = Intent().apply {
                    putExtra(EXTRA_RESULT_STOP_LAT, currentLat)
                    putExtra(EXTRA_RESULT_STOP_LON, currentLon)
                    putExtra(EXTRA_RESULT_STOP_LABEL, stopLabel)
                }
                setResult(Activity.RESULT_OK, resultIntent)
                TransitionHelper.finishSmooth(this)
                return@setOnClickListener
            }
            setSheetStep(stepTwo = true, animate = true)
        }
        binding.tvStep1RadiusChip.setOnClickListener {
            if (!isPickStopMode) {
                setSheetStep(stepTwo = true, animate = true)
            }
        }
        binding.btnChangePinLocation.setOnClickListener {
            setSheetStep(stepTwo = false, animate = true)
        }
        binding.pillCoordinatesActions.setOnClickListener {
            showCoordinatesActionDialog()
        }

        binding.fabMapStyle.setOnClickListener {
            TransitionHelper.animateLayoutChange(binding.mapRoot, 180L)
            binding.cardMapStyleMenu.visibility =
                if (binding.cardMapStyleMenu.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        binding.optMapGoogleDark.setOnClickListener {
            OpenFreeMapStyles.setAutoDayNightEnabled(this, false)
            applyMapStyle(OpenFreeMapStyle.GOOGLE_DARK)
        }
        binding.optMapGoogleLight.setOnClickListener {
            OpenFreeMapStyles.setAutoDayNightEnabled(this, false)
            applyMapStyle(OpenFreeMapStyle.GOOGLE_LIGHT)
        }

        binding.rowToggleAutoDayNight.setOnClickListener {
            binding.switchAutoDayNightMap.toggle()
        }
        binding.switchAutoDayNightMap.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingAutoDayNightSwitch) return@setOnCheckedChangeListener
            OpenFreeMapStyles.setAutoDayNightEnabled(this, isChecked)
            val resolved = OpenFreeMapStyles.getSavedStyle(this)
            syncLayerMenuUi(resolved, OpenFreeMapStyles.is3dBuildingsEnabled(this))
            loadMapStyle(resolved)
        }

        binding.rowToggle3dBuildings.setOnClickListener {
            binding.switch3dBuildings.toggle()
        }

        binding.switch3dBuildings.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncing3dSwitch) return@setOnCheckedChangeListener
            OpenFreeMapStyles.set3dBuildingsEnabled(this, isChecked)
            val savedStyle = OpenFreeMapStyles.getSavedStyle(this)
            mapLibreMap?.style?.let { style ->
                if (style.isFullyLoaded) {
                    MapStyleHelper.applyGoogleNavigationStyling(style, savedStyle, isChecked)
                }
            }
            mapLibreMap?.let { map ->
                val cam = map.cameraPosition
                val target = cam.target ?: return@let
                val nextZoom = if (isChecked && cam.zoom < 15.2) 15.8 else cam.zoom
                val nextTilt = if (isChecked) 40.0 else 0.0
                MapStyleHelper.animateCameraSmooth(
                    map = map,
                    lat = target.latitude,
                    lon = target.longitude,
                    zoom = nextZoom,
                    tilt = nextTilt,
                    durationMs = 800
                )
            }
        }

        binding.fabMyLocation.setOnClickListener {
            if (hasLocationPermission()) {
                if (!GpsEnforcementHelper.isGpsProviderEnabled(this)) {
                    pendingCenterAfterGps = true
                    showGpsEnablePromptIfNeeded(mandatory = false)
                    centerOnCurrentLocation(silentIfUnavailable = true)
                } else {
                    centerOnCurrentLocation(silentIfUnavailable = false)
                }
            } else {
                locationPermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            }
        }

        binding.etAlarmTitle.doAfterTextChanged {
            if (!isProgrammaticTitleUpdate) {
                userEditedTitle = !it.isNullOrBlank() || binding.etAlarmTitle.hasFocus()
            }
        }

        radiusController = SmartRadiusPickerController(
            rootView = binding.includeMapRadius.root,
            initialRadiusMeters = viewModel.uiState.value.radiusMeters
        ) { radius ->
            viewModel.updateRadius(radius)
            binding.tvStep1RadiusChip.text =
                DistanceFormatter.formatRadiusSliderValue(this, radius)
            updateCircleOverlay(currentLat, currentLon, radius)
        }
        binding.tvStep1RadiusChip.text =
            DistanceFormatter.formatRadiusSliderValue(this, viewModel.uiState.value.radiusMeters)

        binding.chipGroupCategory.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: R.id.chipNone
            val cat = when (checkedId) {
                R.id.chipHome -> FavoriteCategory.HOME
                R.id.chipWork -> FavoriteCategory.WORK
                R.id.chipStation -> FavoriteCategory.STATION
                R.id.chipCustom -> FavoriteCategory.CUSTOM
                else -> FavoriteCategory.NONE
            }
            viewModel.updateCategory(cat)
            syncCrosshairPinType(cat)
            if (!userEditedTitle) {
                preFillCategoryTitle(cat)
            }
        }

        binding.btnSharePin.setOnClickListener {
            val state = viewModel.uiState.value
            val label = binding.etAlarmTitle.text?.toString()?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: state.suggestedTitle.ifBlank { state.resolvedAddress }
            val shareText = ShareTripHelper.buildDestinationShareText(
                context = this,
                title = label,
                latitude = currentLat,
                longitude = currentLon,
                radiusMeters = state.radiusMeters
            )
            ShareTripHelper.launchShareSheet(
                context = this,
                text = shareText,
                chooserTitle = getString(R.string.share_chooser_title)
            )
        }

        binding.rowAlarmRingtone.setOnClickListener {
            launchRingtonePicker()
        }

        binding.rowAlarmVibrate.setOnClickListener {
            binding.switchAlarmVibrate.toggle()
        }

        binding.switchAlarmVibrate.setOnCheckedChangeListener { _, isChecked ->
            if (!isSyncingVibrateSwitch) {
                viewModel.updateVibrateEnabled(isChecked)
            }
        }

        binding.btnPickerToggleRoute.setOnClickListener {
            val nextEnabled = !PreAlertPreferences.isNavRouteLineEnabled(this)
            PreAlertPreferences.setNavRouteLineEnabled(this, nextEnabled)
            startOrSyncNavAssistLocationUpdates()
            renderPickerNavAssist()
        }

        binding.btnPickerNavigate.setOnClickListener {
            startNavigateFlowFromPicker()
        }

        binding.btnSaveFavoriteOnly.setOnClickListener {
            submitMapAlarm(activateNow = false)
        }

        binding.btnSaveAlarm.setOnClickListener {
            if (isExistingEditMode) {
                val keepActive = viewModel.uiState.value.existingAlarm?.isActive == true
                submitMapAlarm(activateNow = keepActive)
            } else {
                startNavigateFlowFromPicker()
            }
        }
    }

    private fun startNavigateFlowFromPicker() {
        val state = viewModel.uiState.value
        val isOffline = GpsEnforcementHelper.isOffline(this)
        val enteredTitle = binding.etAlarmTitle.text?.toString()?.trim().orEmpty()
        val label = enteredTitle.ifBlank {
            state.suggestedTitle.ifBlank {
                state.resolvedAddress.ifBlank {
                    getString(R.string.map_picker_top_title)
                }
            }
        }
        val fallbackAddress = if (isOffline) {
            getString(R.string.offline_gps_pin_address, state.latitude, state.longitude)
        } else {
            getString(R.string.map_unknown_address, state.latitude, state.longitude)
        }

        TripAlertSettingsSheet(
            context = this,
            destinationTitle = label,
            initialRadiusMeters = state.radiusMeters.coerceIn(5, 20000),
            initialAlertEnabled = true,
            initialVibrateEnabled = state.vibrateEnabled,
            initialRingtoneUri = state.ringtoneUri,
            initialRingtoneTitle = state.ringtoneTitle,
            onConfirmStart = { selection ->
                if (selection.alertEnabled && !PermissionHelper.hasTrackingLocation(this)) {
                    pendingNavigateSelection = Triple(label, fallbackAddress, selection)
                    locationPermissionLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        )
                    )
                } else {
                    commitPickerNavigateSelection(
                        finalTitle = label,
                        fallbackAddress = fallbackAddress,
                        selection = selection
                    )
                }
            }
        ).show()
    }

    private fun commitPickerNavigateSelection(
        finalTitle: String,
        fallbackAddress: String,
        selection: TripAlertSelection
    ) {
        viewModel.updateRadius(selection.radiusMeters.coerceIn(5, 20000))
        viewModel.updateVibrateEnabled(selection.vibrateEnabled)
        viewModel.updateRingtone(selection.ringtoneUri, selection.ringtoneTitle)
        viewModel.saveAndActivateAlarm(
            title = finalTitle,
            fallbackAddress = fallbackAddress,
            activateNow = selection.alertEnabled
        ) { savedId ->
            if (isDestroyed || isFinishing) return@saveAndActivateAlarm
            if (selection.alertEnabled && PermissionHelper.hasTrackingLocation(this)) {
                PinWakeService.startOrSync(this)
            } else if (!selection.alertEnabled) {
                CircleAlarmPreferences.clearActiveCircleAlarmIdIfMatches(this, savedId)
                viewModel.checkAnyActiveAlarms { hasActive ->
                    if (hasActive && PermissionHelper.hasTrackingLocation(this)) {
                        PinWakeService.startOrSync(this)
                    } else {
                        PinWakeService.stopTracking(this)
                    }
                }
            }
            val proceedNav = {
                NavigationAssistHelper.launchTurnByTurnNavigation(
                    context = this,
                    latitude = currentLat,
                    longitude = currentLon,
                    label = finalTitle,
                    alarmId = savedId,
                    radiusMeters = selection.radiusMeters.coerceIn(5, 20000)
                )
                TransitionHelper.finishSmooth(this)
            }
            if (selection.alertEnabled &&
                !PermissionHelper.hasNotificationPermission(this) &&
                android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU
            ) {
                pendingPostNotifyFinish = proceedNav
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                proceedNav()
            }
        }
    }

    private fun setSheetStep(stepTwo: Boolean, animate: Boolean) {
        isStepTwoDetailsOpen = stepTwo
        if (animate) {
            TransitionHelper.animateLayoutChange(binding.mapRoot, 210L)
        }
        if (stepTwo) {
            binding.cardMapStyleMenu.visibility = View.GONE
        }
        binding.layoutPickerStep1.visibility = if (stepTwo) View.GONE else View.VISIBLE
        binding.scrollPickerForm.visibility = if (stepTwo) View.VISIBLE else View.GONE
        binding.layoutPickerStep2Actions.visibility = if (stepTwo) View.VISIBLE else View.GONE
        binding.btnChangePinLocation.visibility =
            if (stepTwo && !isExistingEditMode) View.VISIBLE else View.GONE
    }

    private fun submitMapAlarm(activateNow: Boolean) {
        val state = viewModel.uiState.value
        val isOffline = GpsEnforcementHelper.isOffline(this)
        val enteredTitle = binding.etAlarmTitle.text?.toString()?.trim().orEmpty()
        val finalTitle = enteredTitle.ifBlank {
            state.suggestedTitle.ifBlank {
                if (isOffline) getString(R.string.offline_gps_pin_title) else ""
            }
        }
        if (finalTitle.isBlank()) {
            binding.tilAlarmTitle.error = getString(R.string.map_error_empty_title)
            return
        }
        binding.tilAlarmTitle.error = null

        if (activateNow && !PermissionHelper.hasTrackingLocation(this)) {
            pendingSaveActivate = true
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
            return
        }

        val fallbackAddress = if (isOffline) {
            getString(R.string.offline_gps_pin_address, state.latitude, state.longitude)
        } else {
            getString(R.string.map_unknown_address, state.latitude, state.longitude)
        }

        viewModel.saveAndActivateAlarm(finalTitle, fallbackAddress, activateNow = activateNow) { savedId ->
            if (isDestroyed || isFinishing) return@saveAndActivateAlarm
            val finishAfterSync = {
                TransitionHelper.finishSmooth(this)
            }
            if (activateNow && PermissionHelper.hasTrackingLocation(this)) {
                PinWakeService.startOrSync(this)
                if (!PermissionHelper.hasNotificationPermission(this) &&
                    android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU
                ) {
                    pendingPostNotifyFinish = finishAfterSync
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    finishAfterSync()
                }
            } else {
                CircleAlarmPreferences.clearActiveCircleAlarmIdIfMatches(this, savedId)
                viewModel.checkAnyActiveAlarms { hasActive ->
                    if (hasActive && PermissionHelper.hasTrackingLocation(this)) {
                        PinWakeService.startOrSync(this)
                    } else {
                        PinWakeService.stopTracking(this)
                    }
                    finishAfterSync()
                }
            }
        }
    }

    private fun showCoordinatesActionDialog() {
        val coordsText = String.format(Locale.US, "%.5f, %.5f", currentLat, currentLon)
        val density = resources.displayMetrics.density
        val pad = (20f * density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val input = EditText(this).apply {
            hint = getString(R.string.coords_paste_hint)
            maxLines = 3
        }
        container.addView(input)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.coords_sheet_title)
            .setMessage(coordsText)
            .setView(container)
            .setNeutralButton(R.string.coords_copy_action) { _, _ ->
                val clipboard = getSystemService(ClipboardManager::class.java)
                clipboard?.setPrimaryClip(ClipData.newPlainText("Pin Wake Coordinates", coordsText))
                Toast.makeText(
                    this,
                    getString(R.string.coords_copied_toast, coordsText),
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.coords_paste_apply) { _, _ ->
                val parsed = MapLinkParser.parse(input.text?.toString())
                if (parsed == null) {
                    Toast.makeText(this, R.string.coords_invalid_toast, Toast.LENGTH_SHORT).show()
                } else {
                    if (!parsed.label.isNullOrBlank() && !userEditedTitle) {
                        setTitleProgrammatically(parsed.label)
                    }
                    lockedGeocodeCoord = null
                    moveCameraTo(
                        lat = parsed.latitude,
                        lon = parsed.longitude,
                        zoom = 16.2,
                        animate = true,
                        triggerReverseGeocode = true
                    )
                }
            }
            .show()
    }

    private fun launchRingtonePicker() {
        pendingRingtoneCallback = null
        launchRingtonePickerWithUri(viewModel.uiState.value.ringtoneUri)
    }

    private fun launchRingtonePickerWithUri(currentUriString: String?) {
        val defaultUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        val existingUri = currentUriString?.let { runCatching { Uri.parse(it) }.getOrNull() } ?: defaultUri
        val pickerIntent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
            putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
            putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, getString(R.string.map_ringtone_label))
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
            putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, defaultUri)
            putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existingUri)
        }
        runCatching { ringtonePickerLauncher.launch(pickerIntent) }
    }

    private fun observeUiState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    var lastCoordsText: String? = null
                    var lastAddressText: String? = null
                    var lastRingtoneText: String? = null
                    var lastResults: List<com.example.data.remote.dto.NominatimPlaceDto>? = null
                    var lastPoiKey: String? = null
                    var lastPoiResults: List<com.example.data.remote.dto.NominatimPlaceDto>? = null

                    viewModel.uiState.collect { state ->
                        val coordsText = String.format(
                            Locale.US,
                            "%.5f, %.5f",
                            state.latitude,
                            state.longitude
                        )
                        if (coordsText != lastCoordsText) {
                            lastCoordsText = coordsText
                            binding.tvCoordinatesMono.text = coordsText
                        }

                        val addressText = when {
                            state.isResolvingAddress -> getString(R.string.map_resolving_address)
                            state.resolvedAddress.isNotBlank() -> state.resolvedAddress
                            GpsEnforcementHelper.isOffline(this@MapPickerActivity) ->
                                getString(R.string.offline_gps_pin_address, state.latitude, state.longitude)
                            else -> getString(R.string.map_unknown_address, state.latitude, state.longitude)
                        }
                        if (addressText != lastAddressText) {
                            lastAddressText = addressText
                            binding.tvResolvedAddress.text = addressText
                        }

                        val ringtoneText = state.ringtoneTitle?.takeIf { it.isNotBlank() }
                            ?: getString(R.string.ringtone_default_alarm)
                        if (ringtoneText != lastRingtoneText) {
                            lastRingtoneText = ringtoneText
                            binding.tvSelectedRingtone.text = ringtoneText
                        }

                        if (binding.switchAlarmVibrate.isChecked != state.vibrateEnabled) {
                            isSyncingVibrateSwitch = true
                            binding.switchAlarmVibrate.isChecked = state.vibrateEnabled
                            isSyncingVibrateSwitch = false
                        }

                        if (!userEditedTitle &&
                            state.suggestedTitle.isNotBlank() &&
                            binding.etAlarmTitle.text.isNullOrBlank()
                        ) {
                            setTitleProgrammatically(state.suggestedTitle)
                        }

                        val searchVis = if (state.isSearching) View.VISIBLE else View.GONE
                        if (binding.progressSearch.visibility != searchVis) {
                            binding.progressSearch.visibility = searchVis
                        }

                        if (state.searchResults !== lastResults && state.searchResults != lastResults) {
                            lastResults = state.searchResults
                            searchAdapter.submitList(state.searchResults)
                        }
                        val hasSearchResults = state.searchResults.isNotEmpty()
                        val wasShowingSearch = binding.cardSearchResults.visibility == View.VISIBLE
                        if (wasShowingSearch != hasSearchResults) {
                            TransitionHelper.animateLayoutChange(binding.mapRoot, 180L)
                            binding.cardSearchResults.visibility =
                                if (hasSearchResults) View.VISIBLE else View.GONE
                            binding.cardPickerNavAssist.visibility =
                                if (hasSearchResults) View.GONE else View.VISIBLE
                        }

                        if (state.activePoiCategoryKey != lastPoiKey || state.searchResults != lastPoiResults) {
                            lastPoiKey = state.activePoiCategoryKey
                            lastPoiResults = state.searchResults
                            mapLibreMap?.style?.let { style ->
                                if (style.isFullyLoaded) renderPoiMarkersOnMap(style, state)
                            }
                            renderPoiFilterChips(state.activePoiCategoryKey)
                        }

                        if (state.searchError) {
                            Toast.makeText(
                                this@MapPickerActivity,
                                R.string.map_search_failed,
                                Toast.LENGTH_SHORT
                            ).show()
                            viewModel.consumeSearchError()
                        }
                    }
                }
                launch {
                    combine(
                        viewModel.allMapPins,
                        viewModel.uiState.map { it.existingAlarm?.id }.distinctUntilChanged()
                    ) { pins, editingId ->
                        pins.filter { it.id != editingId }
                    }.collect { visiblePins ->
                        val style = mapLibreMap?.style ?: return@collect
                        if (style.isFullyLoaded) {
                            val isDark = OpenFreeMapStyles.getSavedStyle(this@MapPickerActivity).isDark
                            MapStyleHelper.ensureSavedPlaceMarkersLayer(
                                context = this@MapPickerActivity,
                                style = style,
                                sourceId = SAVED_PLACES_SOURCE_ID,
                                haloLayerId = SAVED_PLACES_HALO_LAYER_ID,
                                symbolLayerId = SAVED_PLACES_SYMBOL_LAYER_ID,
                                favorites = visiblePins,
                                isDark = isDark
                            )
                        }
                    }
                }
            }
        }
    }

    private fun launchVoiceSearch() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.voice_search_prompt))
        }
        runCatching { voiceSearchLauncher.launch(intent) }
            .onFailure {
                Toast.makeText(this, R.string.voice_search_unavailable, Toast.LENGTH_SHORT).show()
            }
    }

    private fun setupPoiFilterChips() {
        val specs = listOf(
            Triple(binding.chipPoiFuel, "fuel", R.string.poi_query_fuel to R.string.poi_fuel),
            Triple(binding.chipPoiRestaurant, "restaurant", R.string.poi_query_restaurant to R.string.poi_restaurant),
            Triple(binding.chipPoiMosque, "mosque", R.string.poi_query_mosque to R.string.poi_mosque),
            Triple(binding.chipPoiParking, "parking", R.string.poi_query_parking to R.string.poi_parking),
            Triple(binding.chipPoiHospital, "hospital", R.string.poi_query_hospital to R.string.poi_hospital)
        )
        specs.forEach { (view, key, resPair) ->
            view.setOnClickListener {
                val query = getString(resPair.first)
                val displayName = getString(resPair.second)
                val alreadyActive = viewModel.uiState.value.activePoiCategoryKey == key
                if (!alreadyActive) {
                    Toast.makeText(this, getString(R.string.poi_searching_toast, displayName), Toast.LENGTH_SHORT).show()
                }
                val anchorLat = currentLat
                val anchorLon = currentLon
                viewModel.searchNearbyPoi(
                    categoryKey = key,
                    query = query,
                    centerLat = anchorLat,
                    centerLon = anchorLon,
                    languageCode = LanguageManager.getCurrentLanguageCode(this)
                ) { count ->
                    if (isDestroyed || isFinishing) return@searchNearbyPoi
                    if (count == 0) {
                        Toast.makeText(this, getString(R.string.poi_empty_toast, displayName), Toast.LENGTH_SHORT).show()
                    } else if (count > 0) {
                        cancelPendingPickerSingleFix()
                        val pois = viewModel.uiState.value.poiMarkers
                        lockedGeocodeCoord = anchorLat to anchorLon
                        mapLibreMap?.let { map ->
                            MapStyleHelper.fitCameraToPoiCluster(
                                map = map,
                                centerLat = anchorLat,
                                centerLon = anchorLon,
                                pois = pois,
                                preserveCenter = true,
                                animate = true
                            )
                        }
                    }
                }
            }
        }
    }

    private fun renderPoiFilterChips(activeKey: String?) {
        val chips = listOf(
            Triple(binding.chipPoiFuel, binding.tvPoiFuel, "fuel"),
            Triple(binding.chipPoiRestaurant, binding.tvPoiRestaurant, "restaurant"),
            Triple(binding.chipPoiMosque, binding.tvPoiMosque, "mosque"),
            Triple(binding.chipPoiParking, binding.tvPoiParking, "parking"),
            Triple(binding.chipPoiHospital, binding.tvPoiHospital, "hospital")
        )
        val activeColor = ContextCompat.getColor(this, R.color.uber_blue)
        val defaultColor = ContextCompat.getColor(this, R.color.text_primary)
        chips.forEach { (chip, label, key) ->
            val selected = key == activeKey
            chip.setBackgroundResource(if (selected) R.drawable.bg_luxury_glass_pill_cyan else R.drawable.bg_luxury_glass_pill)
            label.setTextColor(if (selected) activeColor else defaultColor)
        }
    }

    private fun renderPoiMarkersOnMap(style: Style, state: MapPickerUiState) {
        val key = state.activePoiCategoryKey.orEmpty()
        val iconRes = when (key) {
            "fuel" -> R.drawable.ic_local_gas_station
            "restaurant" -> R.drawable.ic_restaurant
            "mosque" -> R.drawable.ic_mosque
            "parking" -> R.drawable.ic_local_parking
            "hospital" -> R.drawable.ic_local_hospital
            else -> R.drawable.ic_pin_wake
        }
        MapStyleHelper.ensurePoiMarkersLayer(
            context = this,
            style = style,
            sourceId = POI_SOURCE_ID,
            symbolLayerId = POI_SYMBOL_LAYER_ID,
            pois = state.poiMarkers,
            iconRes = iconRes,
            categoryKey = key,
            isDark = OpenFreeMapStyles.getSavedStyle(this).isDark
        )
    }

    private fun applyMapStyle(style: OpenFreeMapStyle) {
        OpenFreeMapStyles.saveStyle(this, style)
        syncLayerMenuUi(style, OpenFreeMapStyles.is3dBuildingsEnabled(this))
        binding.cardMapStyleMenu.visibility = View.GONE
        loadMapStyle(style)
    }

    private fun syncLayerMenuUi(active: OpenFreeMapStyle, enable3d: Boolean) {
        val options = listOf(
            binding.optMapGoogleDark to OpenFreeMapStyle.GOOGLE_DARK,
            binding.optMapGoogleLight to OpenFreeMapStyle.GOOGLE_LIGHT
        )
        options.forEach { (view, style) ->
            if (style == active) {
                view.setBackgroundResource(R.drawable.bg_badge_cyan)
                view.setTextColor(ContextCompat.getColor(this, R.color.uber_blue))
            } else {
                view.background = null
                view.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            }
        }
        isSyncing3dSwitch = true
        binding.switch3dBuildings.isChecked = enable3d
        isSyncing3dSwitch = false
        isSyncingAutoDayNightSwitch = true
        binding.switchAutoDayNightMap.isChecked = OpenFreeMapStyles.isAutoDayNightEnabled(this)
        isSyncingAutoDayNightSwitch = false
    }

    private fun moveCameraTo(
        lat: Double,
        lon: Double,
        zoom: Double? = null,
        animate: Boolean = true,
        triggerReverseGeocode: Boolean = true
    ) {
        cancelPendingPickerSingleFix()
        currentLat = lat
        currentLon = lon
        val map = mapLibreMap
        if (map == null) {
            pendingCameraTarget = Triple(lat, lon, zoom ?: 15.8)
            updateCircleOverlay(lat, lon, viewModel.uiState.value.radiusMeters)
            if (triggerReverseGeocode) {
                viewModel.onMapCenterSettled(lat, lon, LanguageManager.getCurrentLanguageCode(this))
            }
            return
        }

        val targetZoom = zoom ?: map.cameraPosition.zoom
        val tilt = if (OpenFreeMapStyles.is3dBuildingsEnabled(this) && targetZoom >= 15.0) 32.0 else 0.0
        if (animate) {
            MapStyleHelper.animateCameraSmooth(
                map = map,
                lat = lat,
                lon = lon,
                zoom = targetZoom,
                tilt = tilt,
                durationMs = 800
            )
        } else {
            val position = CameraPosition.Builder()
                .target(LatLng(lat, lon))
                .zoom(targetZoom)
                .tilt(tilt)
                .build()
            map.moveCamera(CameraUpdateFactory.newCameraPosition(position))
        }
        updateCircleOverlay(lat, lon, viewModel.uiState.value.radiusMeters)
        renderPickerNavAssist()
        if (triggerReverseGeocode) {
            viewModel.onMapCenterSettled(lat, lon, LanguageManager.getCurrentLanguageCode(this))
        }
    }

    @SuppressLint("MissingPermission")
    private fun enableLocationComponent(style: Style) {
        if (!hasLocationPermission()) return
        val map = mapLibreMap ?: return
        runCatching {
            val puckAccent = ContextCompat.getColor(this, R.color.uber_blue)
            val options = LocationComponentOptions.builder(this)
                .pulseEnabled(true)
                .pulseColor(puckAccent)
                .foregroundTintColor(puckAccent)
                .accuracyColor(ContextCompat.getColor(this, R.color.geofence_fill))
                .build()

            val activationOptions = LocationComponentActivationOptions.builder(this, style)
                .locationComponentOptions(options)
                .useDefaultLocationEngine(false)
                .locationEngine(safeLocationEngine)
                .build()

            map.locationComponent.apply {
                activateLocationComponent(activationOptions)
                isLocationComponentEnabled = true
                cameraMode = CameraMode.NONE
                renderMode = RenderMode.NORMAL
            }
        }
    }

    private fun cancelPendingPickerSingleFix() {
        activeSingleFixHandle?.cancel()
        activeSingleFixHandle = null
    }

    @SuppressLint("MissingPermission")
    private fun centerOnCurrentLocation(silentIfUnavailable: Boolean = false) {
        if (!hasLocationPermission()) return
        cancelPendingPickerSingleFix()

        activeSingleFixHandle = GpsEnforcementHelper.requestSmartCurrentLocation(
            context = this,
            timeoutMs = 12_000L,
            onImmediateCached = { best ->
                latestUserLocation = best
                moveCameraTo(best.latitude, best.longitude, 16.0, animate = true)
            },
            onFreshFix = { location, shouldMoveCamera ->
                if (isDestroyed || isFinishing) return@requestSmartCurrentLocation
                latestUserLocation = location
                if (shouldMoveCamera) {
                    moveCameraTo(location.latitude, location.longitude, 16.0, animate = true)
                } else {
                    renderPickerNavAssist()
                }
            },
            onRejectedWorseFix = {
                if (!isDestroyed && !isFinishing) {
                    renderPickerNavAssist()
                }
            },
            onNoProviders = { usedCached ->
                if (!usedCached && !silentIfUnavailable) {
                    if (locationManager == null) {
                        Toast.makeText(this, R.string.map_location_unavailable, Toast.LENGTH_SHORT).show()
                    } else {
                        GpsEnforcementHelper.showEnableGpsDialog(
                            context = this,
                            mandatoryForActiveTracking = false
                        )
                    }
                }
            },
            onOfflineWaiting = {
                if (!silentIfUnavailable) {
                    Toast.makeText(this, R.string.offline_gps_waiting_satellite, Toast.LENGTH_SHORT).show()
                }
            },
            onTimeoutFallback = { fallback ->
                if (isDestroyed || isFinishing) return@requestSmartCurrentLocation
                if (fallback != null) {
                    latestUserLocation = fallback
                    moveCameraTo(fallback.latitude, fallback.longitude, 16.0, animate = true)
                } else if (!silentIfUnavailable) {
                    Toast.makeText(this, R.string.map_location_unavailable, Toast.LENGTH_SHORT).show()
                }
            },
            onHandleFinished = { activeSingleFixHandle = null }
        )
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

    private fun selectCategoryChip(category: FavoriteCategory) {
        val chipId = when (category) {
            FavoriteCategory.HOME -> R.id.chipHome
            FavoriteCategory.WORK -> R.id.chipWork
            FavoriteCategory.STATION -> R.id.chipStation
            FavoriteCategory.CUSTOM -> R.id.chipCustom
            FavoriteCategory.NONE -> R.id.chipNone
        }
        binding.chipGroupCategory.check(chipId)
        syncCrosshairPinType(category)
    }

    private fun syncCrosshairPinType(category: FavoriteCategory) {
        val (iconRes, tintColorRes) = when (category) {
            FavoriteCategory.HOME -> R.drawable.ic_home to R.color.uber_green
            FavoriteCategory.WORK -> R.drawable.ic_work to R.color.uber_cta_bg
            FavoriteCategory.STATION -> R.drawable.ic_train to R.color.uber_blue
            FavoriteCategory.CUSTOM -> R.drawable.ic_star to R.color.uber_cta_bg
            FavoriteCategory.NONE -> R.drawable.ic_logo_bell to R.color.uber_cta_bg
        }
        val pinColor = ContextCompat.getColor(this, tintColorRes)
        binding.ivCrosshair.setColorFilter(pinColor)
        binding.ivCrosshairCategoryIcon.setImageResource(iconRes)
        binding.ivCrosshairCategoryIcon.setColorFilter(pinColor)
        binding.ivCrosshairCategoryIcon.animate().cancel()
        binding.ivCrosshairCategoryIcon.scaleX = 0.82f
        binding.ivCrosshairCategoryIcon.scaleY = 0.82f
        binding.ivCrosshairCategoryIcon.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(220L)
            .setInterpolator(OvershootInterpolator(1.8f))
            .start()
    }

    private fun preFillCategoryTitle(category: FavoriteCategory) {
        val title = when (category) {
            FavoriteCategory.HOME -> getString(R.string.fav_home)
            FavoriteCategory.WORK -> getString(R.string.fav_work)
            FavoriteCategory.STATION -> getString(R.string.fav_station)
            else -> return
        }
        setTitleProgrammatically(title)
    }

    private fun setTitleProgrammatically(text: String) {
        isProgrammaticTitleUpdate = true
        binding.etAlarmTitle.setText(text)
        binding.etAlarmTitle.setSelection(text.length)
        isProgrammaticTitleUpdate = false
    }

    private fun hideKeyboard() {
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(binding.etSearchPlace.windowToken, 0)
    }

    override fun onStart() {
        super.onStart()
        binding.mapView.onStart()
    }

    override fun onResume() {
        super.onResume()
        isResumedForNavAssist = true
        binding.mapView.onResume()
        val savedStyle = OpenFreeMapStyles.getSavedStyle(this)
        ThemeManager.applySystemBarIcons(
            activity = this,
            isLightBackground = !savedStyle.isDark,
            isLightNavBar = !ThemeManager.isNightModeActive(this)
        )
        applyLiquidGlassPickerChrome()
        if (hasLocationPermission() && latestUserLocation == null) {
            latestUserLocation = GpsEnforcementHelper.getBestLocation(this)
        }
        startOrSyncNavAssistLocationUpdates()
        renderPickerNavAssist()
        if (GpsEnforcementHelper.isGpsProviderEnabled(this)) {
            if (pendingCenterAfterGps && hasLocationPermission()) {
                pendingCenterAfterGps = false
                centerOnCurrentLocation(silentIfUnavailable = false)
            }
            pendingNavigationAfterGps?.let { action ->
                pendingNavigationAfterGps = null
                action()
            }
        } else {
            pendingNavigationAfterGps = null
        }
    }

    private fun applyLiquidGlassPickerChrome() {
        val isDark = ThemeManager.isNightModeActive(this)
        if (LiquidGlassSettings.isLiquidGlassEnabled(this)) {
            LiquidGlassHelper.applySurface(
                view = binding.bottomSheet,
                isDark = isDark,
                cornerRadiusDp = 28f,
                shadowSpec = LiquidGlassSpec.ShadowSpec.Default
            )
            LiquidGlassHelper.applySurface(
                view = binding.fabMyLocation,
                isDark = isDark,
                cornerRadiusDp = 999f,
                shadowSpec = LiquidGlassSpec.ShadowSpec.Pill
            )
        } else {
            binding.bottomSheet.setBackgroundResource(R.drawable.bg_floating_luxury_card)
            binding.fabMyLocation.setBackgroundResource(R.drawable.glass_circle_fallback)
            LiquidGlassHelper.clearRenderEffect(binding.bottomSheet)
            LiquidGlassHelper.clearRenderEffect(binding.fabMyLocation)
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
            onDismissed = {
                isGpsDialogShowing = false
                pendingCenterAfterGps = false
                pendingNavigationAfterGps = null
            }
        )
    }

    override fun onPause() {
        isResumedForNavAssist = false
        stopNavAssistLocationUpdates()
        binding.mapView.onPause()
        super.onPause()
    }

    override fun onStop() {
        binding.mapView.onStop()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        binding.mapView.onSaveInstanceState(outState)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        binding.mapView.onLowMemory()
    }

    override fun onDestroy() {
        isResumedForNavAssist = false
        stopNavAssistLocationUpdates()
        cancelPendingPickerSingleFix()
        MapStyleHelper.disableLocationComponentSafely(this, mapLibreMap)
        binding.layoutCrosshairContainer.animate().cancel()
        binding.viewPinShadow.animate().cancel()
        binding.mapView.onDestroy()
        super.onDestroy()
    }

    @SuppressLint("MissingPermission")
    private fun startOrSyncNavAssistLocationUpdates() {
        if (!isResumedForNavAssist || !hasLocationPermission()) {
            stopNavAssistLocationUpdates()
            return
        }
        val routeEnabled = PreAlertPreferences.isNavRouteLineEnabled(this)
        val desiredIntervalMs = if (routeEnabled) 4_000L else 10_000L
        if (navAssistLocationListener != null && navAssistIntervalMs == desiredIntervalMs) {
            return
        }

        stopNavAssistLocationUpdates()
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (!GpsEnforcementHelper.isBetterLocation(location, latestUserLocation)) return
                latestUserLocation = location
                if (!isDestroyed && !isFinishing) {
                    renderPickerNavAssist()
                }
            }

            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }

        val lm = locationManager ?: return
        var registeredAny = false
        GpsEnforcementHelper.supportedProviders(lm, includePassive = false).forEach { provider ->
            runCatching {
                lm.requestLocationUpdates(
                    provider,
                    desiredIntervalMs,
                    5f,
                    listener,
                    Looper.getMainLooper()
                )
                registeredAny = true
            }
        }
        if (registeredAny) {
            navAssistLocationListener = listener
            navAssistIntervalMs = desiredIntervalMs
        }
    }

    private fun stopNavAssistLocationUpdates() {
        navAssistLocationListener?.let { listener ->
            runCatching { locationManager?.removeUpdates(listener) }
        }
        navAssistLocationListener = null
        navAssistIntervalMs = -1L
    }

    private fun renderPickerNavAssist() {
        val routeEnabled = PreAlertPreferences.isNavRouteLineEnabled(this)
        if (routeEnabled) {
            binding.btnPickerToggleRoute.setBackgroundResource(R.drawable.bg_luxury_glass_pill_cyan)
            val blue = ContextCompat.getColor(this, R.color.uber_blue)
            binding.ivPickerToggleRoute.setColorFilter(blue)
            binding.tvPickerToggleRoute.setTextColor(blue)
            binding.tvPickerToggleRoute.setText(R.string.nav_assist_route_on)
        } else {
            binding.btnPickerToggleRoute.setBackgroundResource(R.drawable.bg_luxury_glass_pill)
            val secondary = ContextCompat.getColor(this, R.color.text_secondary)
            binding.ivPickerToggleRoute.setColorFilter(secondary)
            binding.tvPickerToggleRoute.setTextColor(secondary)
            binding.tvPickerToggleRoute.setText(R.string.nav_assist_route_off)
        }

        val userLoc = latestUserLocation
            ?: (if (hasLocationPermission()) GpsEnforcementHelper.getBestLocation(this) else null)

        if (userLoc != null) {
            val metrics = NavigationAssistCalculator.computeMetrics(
                currentLat = userLoc.latitude,
                currentLon = userLoc.longitude,
                currentSpeedMps = if (userLoc.hasSpeed()) userLoc.speed else null,
                targetLat = currentLat,
                targetLon = currentLon
            )
            binding.tvPickerNavMetrics.text = NavigationAssistCalculator.formatDistanceAndBearing(
                context = this,
                distanceMeters = metrics.distanceMeters,
                bearingDegrees = metrics.bearingDegrees
            )
            binding.tvPickerNavEta.text = NavigationAssistCalculator.formatEtaCompact(
                context = this,
                etaSeconds = metrics.etaSeconds,
                isLiveSpeed = metrics.isLiveSpeedEta
            )
        } else {
            binding.tvPickerNavMetrics.text = getString(R.string.nav_assist_waiting_gps)
            binding.tvPickerNavEta.text = getString(R.string.nav_assist_eta_unknown)
        }

        val style = mapLibreMap?.style
        if (style != null && style.isFullyLoaded) {
            MapStyleHelper.ensureNavigationRouteLineLayer(
                style = style,
                sourceId = PICKER_NAV_ROUTE_SOURCE_ID,
                lineLayerId = PICKER_NAV_ROUTE_LINE_ID,
                fromLat = userLoc?.latitude,
                fromLon = userLoc?.longitude,
                toLat = currentLat,
                toLon = currentLon,
                visible = routeEnabled,
                belowLayerId = SAVED_PLACES_HALO_LAYER_ID,
                isDark = OpenFreeMapStyles.getSavedStyle(this).isDark
            )
        }
    }

    companion object {
        const val EXTRA_ALARM_ID = "extra_alarm_id"
        const val EXTRA_DEFAULT_CATEGORY = "extra_default_category"
        const val EXTRA_SHARED_LAT = "extra_shared_lat"
        const val EXTRA_SHARED_LON = "extra_shared_lon"
        const val EXTRA_SHARED_LABEL = "extra_shared_label"
        const val EXTRA_SHARED_SEARCH_QUERY = "extra_shared_search_query"
        const val EXTRA_PICK_STOP_MODE = "extra_pick_stop_mode"
        const val EXTRA_RESULT_STOP_LAT = "extra_result_stop_lat"
        const val EXTRA_RESULT_STOP_LON = "extra_result_stop_lon"
        const val EXTRA_RESULT_STOP_LABEL = "extra_result_stop_label"
        const val EXTRA_OVERRIDE_TITLE = "extra_override_title"
        const val EXTRA_OVERRIDE_RADIUS = "extra_override_radius"
        const val EXTRA_OVERRIDE_CATEGORY = "extra_override_category"
        const val EXTRA_OVERRIDE_VIBRATE = "extra_override_vibrate"
        const val EXTRA_HAS_OVERRIDE_RINGTONE = "extra_has_override_ringtone"
        const val EXTRA_OVERRIDE_RINGTONE_URI = "extra_override_ringtone_uri"
        const val EXTRA_OVERRIDE_RINGTONE_TITLE = "extra_override_ringtone_title"
        const val EXTRA_HAS_OVERRIDE_METADATA = "extra_has_override_metadata"
        const val EXTRA_OVERRIDE_NOTE = "extra_override_note"
        const val EXTRA_OVERRIDE_LIST_NAME = "extra_override_list_name"
        const val EXTRA_OVERRIDE_ICON_KEY = "extra_override_icon_key"

        private const val GEOFENCE_SOURCE_ID = "pinwake-geofence-source"
        private const val GEOFENCE_FILL_LAYER_ID = "pinwake-geofence-fill"
        private const val GEOFENCE_LINE_LAYER_ID = "pinwake-geofence-line"
        private const val SAVED_PLACES_SOURCE_ID = "pinwake-saved-places-source"
        private const val SAVED_PLACES_HALO_LAYER_ID = "pinwake-saved-places-halo"
        private const val SAVED_PLACES_SYMBOL_LAYER_ID = "pinwake-saved-places-symbol"
        private const val PICKER_NAV_ROUTE_SOURCE_ID = "pinwake-picker-nav-route-source"
        private const val PICKER_NAV_ROUTE_LINE_ID = "pinwake-picker-nav-route-line"
        private const val POI_SOURCE_ID = "pinwake-picker-poi-source"
        private const val POI_SYMBOL_LAYER_ID = "pinwake-picker-poi-symbol"
    }
}
