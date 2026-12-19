package com.example.ui.circle

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.PinWakeApplication
import com.example.R
import com.example.data.local.entity.FavoriteCategory
import com.example.data.local.entity.GeoAlarmEntity
import com.example.data.local.entity.TripOutcome
import com.example.databinding.ActivityCircleAlarmBinding
import com.example.service.PinWakeService
import com.example.ui.map.SearchResultAdapter
import com.example.util.CircleAlarmPreferences
import com.example.util.DistanceFormatter
import com.example.util.GpsEnforcementHelper
import com.example.util.LanguageManager
import com.example.util.MapStyleHelper
import com.example.util.OpenFreeMapStyles
import com.example.util.PermissionHelper
import com.example.util.SafeMapLocationEngine
import com.example.util.ThemeManager
import com.example.util.TransitionHelper
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.maplibre.android.MapLibre
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.LocationComponentOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.geojson.FeatureCollection
import java.util.Locale
import kotlin.math.roundToInt

class CircleAlarmActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCircleAlarmBinding
    private val repository by lazy { (application as PinWakeApplication).container.repository }
    private val safeLocationEngine by lazy { SafeMapLocationEngine(this) }

    private var circleMap: MapLibreMap? = null
    private var currentLat: Double = 25.2048
    private var currentLon: Double = 55.2708
    private var radiusMeters: Int = 1000
    private var resolvedAddress: String = ""
    private var existingCircleAlarmId: Long = -1L
    private var existingCircleAlarm: GeoAlarmEntity? = null
    private var userEditedTitle: Boolean = false
    private var isProgrammaticTitleUpdate: Boolean = false
    private var isProgrammaticSearchUpdate: Boolean = false
    private var suppressSliderEvent: Boolean = false

    private var selectedRingtoneUri: String? = null
    private var selectedRingtoneTitle: String = ""

    private var reverseJob: Job? = null
    private var searchJob: Job? = null
    private var pendingActivateAfterGps: Boolean = false
    private var pendingActivateAfterPermission: Boolean = false
    private var pendingCenterAfterPermission: Boolean = false
    private var pendingFinishAfterReadinessSettings: Boolean = false
    private var isGpsDialogShowing: Boolean = false

    private lateinit var searchAdapter: SearchResultAdapter

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        promptReadinessAndFinish()
    }

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val granted = PermissionHelper.hasTrackingLocation(this)
        if (granted) {
            circleMap?.style?.let { style ->
                if (style.isFullyLoaded) enableLocationPuck(style)
            }
            if (pendingActivateAfterPermission) {
                pendingActivateAfterPermission = false
                activateCircleAlarmInternal()
            } else if (pendingCenterAfterPermission) {
                pendingCenterAfterPermission = false
                centerOnCurrentGps(silentIfUnavailable = false)
            }
        } else {
            pendingActivateAfterPermission = false
            pendingCenterAfterPermission = false
            Toast.makeText(this, R.string.perm_location_needed_to_arm, Toast.LENGTH_LONG).show()
        }
    }

    private val ringtonePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val pickedUri = result.data?.let {
            IntentCompat.getParcelableExtra(it, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
        }
        val defaultUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        if (pickedUri == null || pickedUri == defaultUri) {
            selectedRingtoneUri = null
            selectedRingtoneTitle = getString(R.string.ringtone_default_alarm)
        } else {
            selectedRingtoneUri = pickedUri.toString()
            selectedRingtoneTitle = runCatching {
                RingtoneManager.getRingtone(this, pickedUri)?.getTitle(this)
            }.getOrNull()?.trim()?.takeIf { it.isNotBlank() }
                ?: pickedUri.lastPathSegment
                ?: getString(R.string.ringtone_default_alarm)
        }
        binding.tvCircleRingtone.text = selectedRingtoneTitle
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!TransitionHelper.isRobolectric()) {
            MapLibre.getInstance(this)
        }
        enableEdgeToEdge()
        binding = ActivityCircleAlarmBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val isDay = !ThemeManager.isNightModeActive(this)
        ThemeManager.applySystemBarIcons(this, isLightBackground = isDay, isLightNavBar = isDay)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.cardCircleSearchResults.visibility == View.VISIBLE) {
                    binding.cardCircleSearchResults.visibility = View.GONE
                    return
                }
                TransitionHelper.finishSmooth(this@CircleAlarmActivity)
            }
        })

        selectedRingtoneTitle = getString(R.string.ringtone_default_alarm)
        binding.tvCircleRingtone.text = selectedRingtoneTitle

        if (!TransitionHelper.isRobolectric()) {
            binding.circleMapView.onCreate(savedInstanceState)
        }

        applyInsets()
        setupSearch()
        setupControls()
        initInitialStateAndMap()
    }

    private fun applyInsets() {
        val baseTop = binding.layoutCircleTopControls.paddingTop
        val baseBottom = binding.cardCircleBottomSheet.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.circleRoot) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val targetTop = baseTop + sysBars.top
            if (binding.layoutCircleTopControls.paddingTop != targetTop) {
                binding.layoutCircleTopControls.updatePadding(top = targetTop)
            }
            val targetBottom = baseBottom + sysBars.bottom
            if (binding.cardCircleBottomSheet.paddingBottom != targetBottom) {
                binding.cardCircleBottomSheet.updatePadding(bottom = targetBottom)
            }
            insets
        }
    }

    private fun initInitialStateAndMap() {
        val intentAlarmId = intent.getLongExtra(EXTRA_ALARM_ID, -1L)
        val hasExplicitCoords = intent.hasExtra(EXTRA_INITIAL_LAT) && intent.hasExtra(EXTRA_INITIAL_LON)
        val initialLat = intent.getDoubleExtra(EXTRA_INITIAL_LAT, Double.NaN)
        val initialLon = intent.getDoubleExtra(EXTRA_INITIAL_LON, Double.NaN)
        val initialTitle = intent.getStringExtra(EXTRA_INITIAL_TITLE).orEmpty().trim()

        lifecycleScope.launch {
            val storedId = when {
                intentAlarmId > 0L -> intentAlarmId
                hasExplicitCoords -> -1L
                else -> CircleAlarmPreferences.getActiveCircleAlarmId(this@CircleAlarmActivity)
            }
            val loaded = if (storedId > 0L) repository.getAlarmById(storedId) else null
            if (loaded != null && loaded.isActive) {
                existingCircleAlarmId = loaded.id
                existingCircleAlarm = loaded
                currentLat = loaded.latitude
                currentLon = loaded.longitude
                radiusMeters = loaded.radiusMeters.coerceIn(50, 20000)
                resolvedAddress = loaded.address
                selectedRingtoneUri = loaded.ringtoneUri
                selectedRingtoneTitle = loaded.ringtoneTitle?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.ringtone_default_alarm)
                binding.tvCircleRingtone.text = selectedRingtoneTitle
                binding.switchCircleVibrate.isChecked = loaded.vibrateEnabled
                setTitleProgrammatically(loaded.title)
                binding.btnActivateCircleAlarm.setText(R.string.circle_alarm_update)
                binding.btnStopCircleAlarm.visibility = View.VISIBLE
            } else if (hasExplicitCoords && !initialLat.isNaN() && !initialLon.isNaN()) {
                currentLat = initialLat
                currentLon = initialLon
                radiusMeters = intent.getIntExtra(EXTRA_INITIAL_RADIUS, 1000).coerceIn(50, 20000)
                if (initialTitle.isNotBlank()) {
                    setTitleProgrammatically(initialTitle)
                }
                reverseGeocodeCenter(currentLat, currentLon)
            } else {
                val gpsLoc = if (PermissionHelper.hasTrackingLocation(this@CircleAlarmActivity)) {
                    GpsEnforcementHelper.getBestLocation(this@CircleAlarmActivity)
                } else {
                    null
                }
                if (gpsLoc != null) {
                    currentLat = gpsLoc.latitude
                    currentLon = gpsLoc.longitude
                } else {
                    val (fbLat, fbLon) = GpsEnforcementHelper.resolveFallbackStartCoordinates(this@CircleAlarmActivity)
                    currentLat = fbLat
                    currentLon = fbLon
                }
                reverseGeocodeCenter(currentLat, currentLon)
            }

            syncRadiusUi(fitCamera = true, animateCamera = false)
            updateCoordsUi()
            setupMapIfReady()
        }
    }

    private fun setupMapIfReady() {
        if (TransitionHelper.isRobolectric()) return
        binding.circleMapView.getMapAsync { map ->
            if (isDestroyed || isFinishing) return@getMapAsync
            circleMap = map
            MapStyleHelper.configureHighPrecisionMap(
                context = this,
                mapView = binding.circleMapView,
                map = map,
                allowGestures = true
            )
            map.addOnMapClickListener { point ->
                binding.cardCircleSearchResults.visibility = View.GONE
                currentLat = point.latitude
                currentLon = point.longitude
                updateCoordsUi()
                updateCircleOverlayOnMap()
                fitCircleOnMap(animate = true)
                reverseGeocodeCenter(currentLat, currentLon)
                true
            }
            applyMapStyle()
        }
    }

    private fun applyMapStyle() {
        val map = circleMap ?: return
        val styleOption = OpenFreeMapStyles.getSavedStyle(this)
        val enable3d = OpenFreeMapStyles.is3dBuildingsEnabled(this)
        ThemeManager.applySystemBarIcons(
            this,
            isLightBackground = !styleOption.isDark,
            isLightNavBar = !ThemeManager.isNightModeActive(this)
        )
        map.setStyle(Style.Builder().fromUri(styleOption.styleUrl)) { loadedStyle ->
            if (isDestroyed || isFinishing) return@setStyle
            MapStyleHelper.applyGoogleNavigationStyling(
                style = loadedStyle,
                mode = styleOption,
                enable3dBuildings = enable3d
            )
            enableLocationPuck(loadedStyle)
            updateCircleOverlayOnMap()
            fitCircleOnMap(animate = false)
        }
    }

    @Suppress("MissingPermission")
    private fun enableLocationPuck(style: Style) {
        if (!PermissionHelper.hasTrackingLocation(this)) return
        val map = circleMap ?: return
        runCatching {
            val puckColor = ContextCompat.getColor(this, R.color.uber_blue)
            val options = LocationComponentOptions.builder(this)
                .pulseEnabled(true)
                .pulseColor(puckColor)
                .foregroundTintColor(puckColor)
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
                renderMode = RenderMode.NORMAL
            }
        }
    }

    private fun updateCircleOverlayOnMap() {
        val style = circleMap?.style ?: return
        if (!style.isFullyLoaded) return
        val isDark = OpenFreeMapStyles.getSavedStyle(this).isDark
        val circleFeature = MapStyleHelper.createGeodesicCircleFeature(
            lat = currentLat,
            lon = currentLon,
            radiusMeters = radiusMeters,
            steps = 72
        )
        MapStyleHelper.ensureGeofenceCircleLayers(
            style = style,
            sourceId = CIRCLE_GEO_SOURCE_ID,
            fillLayerId = CIRCLE_GEO_FILL_ID,
            lineLayerId = CIRCLE_GEO_LINE_ID,
            features = FeatureCollection.fromFeatures(listOf(circleFeature)),
            isDark = isDark
        )
        val previewEntity = GeoAlarmEntity(
            id = existingCircleAlarmId.coerceAtLeast(1L),
            title = binding.etCircleZoneName.text?.toString()?.trim()?.ifBlank {
                getString(R.string.circle_alarm_title)
            } ?: getString(R.string.circle_alarm_title),
            address = resolvedAddress,
            latitude = currentLat,
            longitude = currentLon,
            radiusMeters = radiusMeters,
            isActive = true,
            favoriteCategory = FavoriteCategory.NONE,
            customIconKey = "bell"
        )
        MapStyleHelper.ensureSavedPlaceMarkersLayer(
            context = this,
            style = style,
            sourceId = CIRCLE_CENTER_SOURCE_ID,
            haloLayerId = CIRCLE_CENTER_HALO_ID,
            symbolLayerId = CIRCLE_CENTER_SYMBOL_ID,
            favorites = listOf(previewEntity),
            isDark = isDark
        )
    }

    private fun fitCircleOnMap(animate: Boolean = true) {
        val map = circleMap ?: return
        val density = resources.displayMetrics.density
        val topPad = (binding.layoutCircleTopControls.bottom.takeIf { it > 0 } ?: (120f * density).toInt()) +
            (28f * density).toInt()
        val sheetHeight = binding.cardCircleBottomSheet.height.takeIf { it > 0 } ?: (340f * density).toInt()
        val resizeHeight = binding.layoutCircleResizeBar.height.takeIf { it > 0 } ?: (60f * density).toInt()
        val bottomPad = sheetHeight + resizeHeight + (28f * density).toInt()
        MapStyleHelper.fitCameraToCircle(
            map = map,
            lat = currentLat,
            lon = currentLon,
            radiusMeters = radiusMeters,
            paddingLeft = (48f * density).toInt(),
            paddingTop = topPad,
            paddingRight = (48f * density).toInt(),
            paddingBottom = bottomPad,
            animate = animate
        )
    }

    private fun setupSearch() {
        searchAdapter = SearchResultAdapter { place ->
            hideKeyboard()
            binding.cardCircleSearchResults.visibility = View.GONE
            isProgrammaticSearchUpdate = true
            binding.etCircleSearch.setText(place.shortTitle())
            binding.etCircleSearch.setSelection(binding.etCircleSearch.text?.length ?: 0)
            isProgrammaticSearchUpdate = false

            currentLat = place.latitudeDouble()
            currentLon = place.longitudeDouble()
            resolvedAddress = place.compactAddress().ifBlank { place.shortTitle() }
            if (!userEditedTitle || binding.etCircleZoneName.text.isNullOrBlank()) {
                setTitleProgrammatically(place.shortTitle())
            }
            updateCoordsUi()
            updateCircleOverlayOnMap()
            fitCircleOnMap(animate = true)
        }

        binding.rvCircleSearchResults.apply {
            layoutManager = LinearLayoutManager(this@CircleAlarmActivity)
            adapter = searchAdapter
        }

        binding.etCircleSearch.doAfterTextChanged { editable ->
            val q = editable?.toString().orEmpty()
            binding.btnCircleClearSearch.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
            if (isProgrammaticSearchUpdate) return@doAfterTextChanged
            searchJob?.cancel()
            val trimmed = q.trim()
            if (trimmed.length < 2) {
                binding.cardCircleSearchResults.visibility = View.GONE
                return@doAfterTextChanged
            }
            searchJob = lifecycleScope.launch {
                delay(380L)
                binding.cardCircleSearchResults.visibility = View.VISIBLE
                binding.progressCircleSearch.visibility = View.VISIBLE
                val res = repository.searchPlaces(
                    query = trimmed,
                    languageCode = LanguageManager.getCurrentLanguageCode(this@CircleAlarmActivity),
                    biasLat = currentLat,
                    biasLon = currentLon
                )
                binding.progressCircleSearch.visibility = View.GONE
                val list = res.getOrDefault(emptyList())
                searchAdapter.submitList(list)
                if (list.isEmpty()) {
                    binding.cardCircleSearchResults.visibility = View.GONE
                }
            }
        }

        binding.etCircleSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard()
                true
            } else {
                false
            }
        }

        binding.btnCircleClearSearch.setOnClickListener {
            isProgrammaticSearchUpdate = true
            binding.etCircleSearch.setText("")
            isProgrammaticSearchUpdate = false
            binding.cardCircleSearchResults.visibility = View.GONE
        }
    }

    private fun setupControls() {
        binding.btnCircleBack.setOnClickListener { TransitionHelper.finishSmooth(this) }

        listOf(
            binding.btnCircleBack,
            binding.btnCircleMyLocation,
            binding.btnCircleShrinkFloat,
            binding.tvCircleFloatRadiusBadge,
            binding.btnCircleEnlargeFloat,
            binding.rowCircleRingtone,
            binding.btnStopCircleAlarm,
            binding.btnActivateCircleAlarm
        ).forEach { TransitionHelper.attachLuxuryPressFeedback(it) }

        binding.etCircleZoneName.doAfterTextChanged {
            if (!isProgrammaticTitleUpdate) {
                userEditedTitle = !it.isNullOrBlank() || binding.etCircleZoneName.hasFocus()
            }
        }

        val presetChips: List<Pair<Int, TextView>> = listOf(
            100 to binding.chipCircle100m,
            500 to binding.chipCircle500m,
            1000 to binding.chipCircle1km,
            2000 to binding.chipCircle2km,
            5000 to binding.chipCircle5km,
            10000 to binding.chipCircle10km
        )
        presetChips.forEach { (preset, chip) ->
            chip.setOnClickListener {
                radiusMeters = preset
                syncRadiusUi(fitCamera = true, animateCamera = true)
            }
        }

        binding.btnCircleShrinkFloat.setOnClickListener {
            radiusMeters = stepRadius(radiusMeters, increasing = false)
            syncRadiusUi(fitCamera = true, animateCamera = true)
        }

        binding.btnCircleEnlargeFloat.setOnClickListener {
            radiusMeters = stepRadius(radiusMeters, increasing = true)
            syncRadiusUi(fitCamera = true, animateCamera = true)
        }

        binding.tvCircleFloatRadiusBadge.setOnClickListener {
            fitCircleOnMap(animate = true)
        }

        binding.sliderCircleRadius.addOnChangeListener { _, value, fromUser ->
            if (suppressSliderEvent) return@addOnChangeListener
            val snapped = (((value.roundToInt()) / 50.0).roundToInt() * 50).coerceIn(50, 20000)
            radiusMeters = snapped
            syncRadiusUi(fitCamera = false, animateCamera = false)
            if (fromUser) {
                fitCircleOnMap(animate = false)
            }
        }

        binding.btnCircleMyLocation.setOnClickListener {
            if (PermissionHelper.hasTrackingLocation(this)) {
                if (!GpsEnforcementHelper.isGpsProviderEnabled(this)) {
                    showGpsEnablePromptIfNeeded(mandatory = false)
                } else {
                    centerOnCurrentGps(silentIfUnavailable = false)
                }
            } else {
                pendingCenterAfterPermission = true
                locationPermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            }
        }

        binding.rowCircleRingtone.setOnClickListener {
            val defaultUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            val existingUri = selectedRingtoneUri?.let { runCatching { Uri.parse(it) }.getOrNull() } ?: defaultUri
            val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, getString(R.string.map_ringtone_label))
                putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, defaultUri)
                putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existingUri)
            }
            runCatching { ringtonePickerLauncher.launch(intent) }
        }

        binding.rowCircleVibrate.setOnClickListener {
            binding.switchCircleVibrate.toggle()
        }

        binding.btnStopCircleAlarm.setOnClickListener {
            val stopId = existingCircleAlarmId
            if (stopId > 0L) {
                lifecycleScope.launch {
                    val existing = repository.getAlarmById(stopId)
                    if (existing != null && existing.isActive) {
                        repository.recordTripOutcome(existing, TripOutcome.CANCELLED)
                    }
                    repository.setAlarmActive(stopId, false, null)
                    CircleAlarmPreferences.markCircleAlarmId(this@CircleAlarmActivity, stopId, isCircle = false)
                    CircleAlarmPreferences.clearActiveCircleAlarmIdIfMatches(this@CircleAlarmActivity, stopId)
                    if (repository.getActiveAlarmsOnce().isEmpty()) {
                        PinWakeService.stopTracking(this@CircleAlarmActivity)
                    } else {
                        PinWakeService.startOrSync(this@CircleAlarmActivity)
                    }
                    Toast.makeText(this@CircleAlarmActivity, R.string.circle_alarm_stopped_toast, Toast.LENGTH_SHORT).show()
                    TransitionHelper.finishSmooth(this@CircleAlarmActivity)
                }
            }
        }

        binding.btnActivateCircleAlarm.setOnClickListener {
            activateCircleAlarm()
        }
    }

    private fun activateCircleAlarm() {
        if (!PermissionHelper.hasTrackingLocation(this)) {
            pendingActivateAfterPermission = true
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
            return
        }
        activateCircleAlarmInternal()
    }

    private fun activateCircleAlarmInternal() {
        val rawTitle = binding.etCircleZoneName.text?.toString()?.trim().orEmpty()
        val finalTitle = rawTitle.ifBlank { getString(R.string.circle_alarm_title) }
        val finalAddress = resolvedAddress.ifBlank {
            getString(R.string.map_unknown_address, currentLat, currentLon)
        }
        val previous = existingCircleAlarm
        val now = System.currentTimeMillis()
        val entity = GeoAlarmEntity(
            id = if (existingCircleAlarmId > 0L) existingCircleAlarmId else 0L,
            title = finalTitle,
            address = finalAddress,
            latitude = currentLat,
            longitude = currentLon,
            radiusMeters = radiusMeters.coerceIn(50, 20000),
            isActive = true,
            isFavorite = previous?.isFavorite ?: false,
            favoriteCategory = previous?.favoriteCategory ?: FavoriteCategory.NONE,
            vibrateEnabled = binding.switchCircleVibrate.isChecked,
            ringtoneUri = selectedRingtoneUri,
            ringtoneTitle = selectedRingtoneTitle,
            note = previous?.note.orEmpty(),
            customListName = previous?.customListName.orEmpty(),
            customIconKey = previous?.customIconKey?.ifBlank { "bell" } ?: "bell",
            lastDistanceMeters = null,
            snoozedUntilMs = 0L,
            createdAt = previous?.createdAt ?: now,
            updatedAt = now
        )
        lifecycleScope.launch {
            val savedId = repository.saveAlarm(entity)
            CircleAlarmPreferences.setActiveCircleAlarmId(this@CircleAlarmActivity, savedId)
            PinWakeService.startOrSync(this@CircleAlarmActivity)
            val distStr = DistanceFormatter.formatRadiusSliderValue(this@CircleAlarmActivity, radiusMeters)
            Toast.makeText(
                this@CircleAlarmActivity,
                getString(R.string.circle_alarm_activated_toast, finalTitle, distStr),
                Toast.LENGTH_SHORT
            ).show()
            if (!GpsEnforcementHelper.isGpsProviderEnabled(this@CircleAlarmActivity)) {
                Toast.makeText(this@CircleAlarmActivity, R.string.hero_from_gps_off, Toast.LENGTH_LONG).show()
            }
            if (!PermissionHelper.hasNotificationPermission(this@CircleAlarmActivity) &&
                android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                promptReadinessAndFinish()
            }
        }
    }

    private fun promptReadinessAndFinish() {
        PermissionHelper.promptMandatoryBackgroundReadinessIfNeeded(
            activity = this@CircleAlarmActivity,
            onOpenedSettings = {
                pendingFinishAfterReadinessSettings = true
            },
            onComplete = {
                if (!isDestroyed && !isFinishing) {
                    TransitionHelper.finishSmooth(this@CircleAlarmActivity)
                }
            }
        )
    }

    private fun centerOnCurrentGps(silentIfUnavailable: Boolean) {
        val loc = GpsEnforcementHelper.getBestLocation(this)
        if (loc == null) {
            if (!silentIfUnavailable) {
                Toast.makeText(this, R.string.map_location_unavailable, Toast.LENGTH_SHORT).show()
            }
            return
        }
        currentLat = loc.latitude
        currentLon = loc.longitude
        updateCoordsUi()
        updateCircleOverlayOnMap()
        fitCircleOnMap(animate = true)
        reverseGeocodeCenter(currentLat, currentLon)
    }

    private fun reverseGeocodeCenter(lat: Double, lon: Double) {
        binding.tvCircleAddress.setText(R.string.map_resolving_address)
        reverseJob?.cancel()
        reverseJob = lifecycleScope.launch {
            delay(350L)
            val res = repository.reverseGeocode(
                latitude = lat,
                longitude = lon,
                languageCode = LanguageManager.getCurrentLanguageCode(this@CircleAlarmActivity)
            )
            res.onSuccess { place ->
                resolvedAddress = place.compactAddress().ifBlank { place.shortTitle() }
                binding.tvCircleAddress.text = resolvedAddress
                if (!userEditedTitle && binding.etCircleZoneName.text.isNullOrBlank()) {
                    setTitleProgrammatically(place.shortTitle())
                }
            }.onFailure {
                resolvedAddress = getString(R.string.map_unknown_address, lat, lon)
                binding.tvCircleAddress.text = resolvedAddress
            }
        }
    }

    private fun syncRadiusUi(fitCamera: Boolean, animateCamera: Boolean) {
        val clamped = ((radiusMeters / 50.0).roundToInt() * 50).coerceIn(50, 20000)
        radiusMeters = clamped
        suppressSliderEvent = true
        binding.sliderCircleRadius.value = clamped.toFloat()
        suppressSliderEvent = false

        val label = DistanceFormatter.formatRadiusSliderValue(this, clamped)
        binding.tvCircleFloatRadiusBadge.text = label

        val activeColor = ContextCompat.getColor(this, R.color.uber_blue)
        val inactiveColor = ContextCompat.getColor(this, R.color.text_secondary)
        val chips = listOf(
            100 to binding.chipCircle100m,
            500 to binding.chipCircle500m,
            1000 to binding.chipCircle1km,
            2000 to binding.chipCircle2km,
            5000 to binding.chipCircle5km,
            10000 to binding.chipCircle10km
        )
        chips.forEach { (preset, chip) ->
            val selected = preset == clamped
            chip.setBackgroundResource(
                if (selected) R.drawable.bg_badge_cyan else R.drawable.bg_luxury_glass_pill
            )
            chip.setTextColor(if (selected) activeColor else inactiveColor)
        }

        updateCircleOverlayOnMap()
        if (fitCamera) {
            fitCircleOnMap(animate = animateCamera)
        }
    }

    private fun updateCoordsUi() {
        binding.tvCircleCoords.text = String.format(Locale.US, "%.4f, %.4f", currentLat, currentLon)
    }

    private fun setTitleProgrammatically(value: String) {
        isProgrammaticTitleUpdate = true
        binding.etCircleZoneName.setText(value)
        binding.etCircleZoneName.setSelection(value.length)
        isProgrammaticTitleUpdate = false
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
                pendingActivateAfterGps = false
            }
        )
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(binding.etCircleSearch.windowToken, 0)
    }

    override fun onStart() {
        super.onStart()
        if (!TransitionHelper.isRobolectric()) binding.circleMapView.onStart()
    }

    override fun onResume() {
        super.onResume()
        if (!TransitionHelper.isRobolectric()) binding.circleMapView.onResume()
        val isDay = !ThemeManager.isNightModeActive(this)
        ThemeManager.applySystemBarIcons(this, isLightBackground = isDay, isLightNavBar = isDay)
        if (pendingFinishAfterReadinessSettings) {
            pendingFinishAfterReadinessSettings = false
            TransitionHelper.finishSmooth(this)
            return
        }
        if (pendingActivateAfterGps && GpsEnforcementHelper.isGpsProviderEnabled(this)) {
            pendingActivateAfterGps = false
            activateCircleAlarm()
        }
    }

    override fun onPause() {
        if (!TransitionHelper.isRobolectric()) binding.circleMapView.onPause()
        super.onPause()
    }

    override fun onStop() {
        if (!TransitionHelper.isRobolectric()) binding.circleMapView.onStop()
        super.onStop()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (!TransitionHelper.isRobolectric()) binding.circleMapView.onLowMemory()
    }

    override fun onDestroy() {
        reverseJob?.cancel()
        searchJob?.cancel()
        if (!TransitionHelper.isRobolectric()) {
            MapStyleHelper.disableLocationComponentSafely(this, circleMap)
            binding.circleMapView.onDestroy()
        }
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!TransitionHelper.isRobolectric()) binding.circleMapView.onSaveInstanceState(outState)
    }

    companion object {
        const val EXTRA_ALARM_ID = "extra_circle_alarm_id"
        const val EXTRA_INITIAL_LAT = "extra_circle_initial_lat"
        const val EXTRA_INITIAL_LON = "extra_circle_initial_lon"
        const val EXTRA_INITIAL_TITLE = "extra_circle_initial_title"
        const val EXTRA_INITIAL_RADIUS = "extra_circle_initial_radius"

        private const val CIRCLE_GEO_SOURCE_ID = "pinwake-circle-geo-source"
        private const val CIRCLE_GEO_FILL_ID = "pinwake-circle-geo-fill"
        private const val CIRCLE_GEO_LINE_ID = "pinwake-circle-geo-line"
        private const val CIRCLE_CENTER_SOURCE_ID = "pinwake-circle-center-source"
        private const val CIRCLE_CENTER_HALO_ID = "pinwake-circle-center-halo"
        private const val CIRCLE_CENTER_SYMBOL_ID = "pinwake-circle-center-symbol"

        internal fun stepRadius(currentMeters: Int, increasing: Boolean): Int {
            val step = when {
                increasing && currentMeters < 500 -> 100
                !increasing && currentMeters <= 500 -> 100
                increasing && currentMeters < 2000 -> 250
                !increasing && currentMeters <= 2000 -> 250
                increasing && currentMeters < 5000 -> 500
                !increasing && currentMeters <= 5000 -> 500
                else -> 1000
            }
            val next = if (increasing) currentMeters + step else currentMeters - step
            return next.coerceIn(50, 20000)
        }
    }
}
