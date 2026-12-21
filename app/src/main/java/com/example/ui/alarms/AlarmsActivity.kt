package com.example.ui.alarms

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.PopupMenu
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.PinWakeApplication
import com.example.R
import com.example.data.local.entity.FavoriteCategory
import com.example.data.local.entity.GeoAlarmEntity
import com.example.databinding.ActivityAlarmsBinding
import com.example.service.PinWakeService
import com.example.ui.circle.CircleAlarmActivity
import com.example.ui.common.QuickEditAlarmSheet
import com.example.ui.common.TripAlertSelection
import com.example.ui.common.TripAlertSettingsSheet
import com.example.ui.dashboard.AlarmAdapter
import com.example.ui.dashboard.DashboardUiState
import com.example.ui.dashboard.DashboardViewModel
import com.example.ui.map.MapPickerActivity
import com.example.util.BottomNavHelper
import com.example.util.BottomNavTab
import com.example.util.CircleAlarmPreferences
import com.example.util.GpsEnforcementHelper
import com.example.util.NavigationAssistHelper
import com.example.util.PermissionHelper
import com.example.util.ShareTripHelper
import com.example.util.ThemeManager
import com.example.util.TransitionHelper
import com.example.util.diagnostics.AppErrorLogger
import com.google.android.material.chip.Chip
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch

class AlarmsActivity : AppCompatActivity() {

    private enum class AlarmFilter { ALL, FAVORITES, CIRCLE, ALARMS, CUSTOM_LIST }

    private lateinit var binding: ActivityAlarmsBinding

    private val viewModel: DashboardViewModel by viewModels {
        val container = (application as PinWakeApplication).container
        DashboardViewModel.Factory(container.repository, container.apkUpdateManager)
    }

    private lateinit var alarmAdapter: AlarmAdapter
    private var pendingNavAlarm: GeoAlarmEntity? = null
    private var pendingNavAlertSelection: TripAlertSelection? = null
    private var pendingToggleAlarm: GeoAlarmEntity? = null
    private var isGpsDialogShowing = false
    private var activeFilter: AlarmFilter = AlarmFilter.ALL
    private var selectedCustomListName: String? = null
    private val dynamicListChipIds = linkedMapOf<Int, String>()
    private var lastState: DashboardUiState = DashboardUiState()
    private var ringtoneCallback: ((uri: String?, title: String) -> Unit)? = null
    private var pendingPostNotificationNav: (() -> Unit)? = null

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        val pending = pendingPostNotificationNav
        pendingPostNotificationNav = null
        pending?.invoke()
    }

    private val ringtonePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = ringtoneCallback
        ringtoneCallback = null
        if (result.resultCode != Activity.RESULT_OK || callback == null) return@registerForActivityResult
        val pickedUri = result.data?.let {
            IntentCompat.getParcelableExtra(it, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
        }
        val defaultUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        if (pickedUri == null || pickedUri == defaultUri) {
            callback(null, getString(R.string.ringtone_default_alarm))
        } else {
            val resolvedTitle = runCatching {
                RingtoneManager.getRingtone(this, pickedUri)?.getTitle(this)
            }.getOrNull()
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: pickedUri.lastPathSegment
                ?: getString(R.string.ringtone_default_alarm)
            callback(pickedUri.toString(), resolvedTitle.take(80))
        }
    }

    private val fineLocationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val toggleTarget = pendingToggleAlarm
        pendingToggleAlarm = null
        if (toggleTarget != null) {
            if (PermissionHelper.hasTrackingLocation(this)) {
                commitToggleAlarmActive(toggleTarget, enable = true)
            } else {
                Toast.makeText(this, R.string.perm_location_needed_to_arm, Toast.LENGTH_LONG).show()
            }
            return@registerForActivityResult
        }

        val alarm = pendingNavAlarm
        val selection = pendingNavAlertSelection
        pendingNavAlarm = null
        pendingNavAlertSelection = null
        if (alarm == null || selection == null) return@registerForActivityResult

        if (PermissionHelper.hasTrackingLocation(this)) {
            commitNavigationWithSelection(alarm, selection)
        } else {
            Toast.makeText(this, R.string.perm_location_needed_to_arm, Toast.LENGTH_LONG).show()
            launchNavigationOnly(alarm, selection.radiusMeters)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityAlarmsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val isDay = !ThemeManager.isNightModeActive(this)
        ThemeManager.applySystemBarIcons(
            this,
            isLightBackground = isDay,
            isLightNavBar = isDay
        )

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                TransitionHelper.finishSmooth(this@AlarmsActivity)
            }
        })

        applyInsets()
        setupBottomNav()
        setupRecyclerView()
        setupControls()
        observeUiState()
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
        ViewCompat.requestApplyInsets(binding.rootAlarms)
        alarmAdapter.updateCircleAlarmIds(CircleAlarmPreferences.getCircleAlarmIds(this))
    }

    private fun setupBottomNav() {
        BottomNavHelper.bind(
            activity = this,
            rootView = binding.root,
            activeTab = BottomNavTab.ALARMS,
            onPinNewClick = { openMapPicker() }
        )
    }

    private fun applyInsets() {
        val density = resources.displayMetrics.density
        val baseTopBarPad = binding.alarmsTopBar.paddingTop
        val fabGapAboveDock = (14f * density).toInt()
        val listGapAboveFab = (72f * density).toInt()
        var currentTopInset = 0
        var currentBottomInset = 0

        fun updateListPadding() {
            val headerH = binding.alarmsHeaderContainer.height
            val minHeader = (128f * density).toInt() + currentTopInset
            val targetTop = maxOf(headerH, minHeader) + (8f * density).toInt()
            val dockOccupied = BottomNavHelper.computeOccupiedBottomPx(this, currentBottomInset)
            val targetBottom = dockOccupied + fabGapAboveDock + listGapAboveFab
            if (binding.rvAlarmsPage.paddingTop != targetTop ||
                binding.rvAlarmsPage.paddingBottom != targetBottom
            ) {
                binding.rvAlarmsPage.updatePadding(
                    top = targetTop,
                    bottom = targetBottom
                )
            }
        }

        binding.alarmsHeaderContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateListPadding()
        }

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootAlarms) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            currentTopInset = sysBars.top
            currentBottomInset = sysBars.bottom

            val targetTopBarPad = baseTopBarPad + sysBars.top
            if (binding.alarmsTopBar.paddingTop != targetTopBarPad) {
                binding.alarmsTopBar.updatePadding(top = targetTopBarPad)
            }

            val fabParams = binding.fabAlarmsPageNew.layoutParams as FrameLayout.LayoutParams
            val targetFabMargin = BottomNavHelper.computeOccupiedBottomPx(this, sysBars.bottom) + fabGapAboveDock
            if (fabParams.bottomMargin != targetFabMargin) {
                fabParams.bottomMargin = targetFabMargin
                binding.fabAlarmsPageNew.layoutParams = fabParams
            }

            BottomNavHelper.applyBottomInset(binding.root, sysBars.bottom)

            updateListPadding()
            insets
        }
    }

    private fun setupRecyclerView() {
        alarmAdapter = AlarmAdapter(
            onToggleActive = { alarm, enable ->
                toggleAlarmActive(alarm, enable)
            },
            onEditClick = { alarm ->
                if (CircleAlarmPreferences.getCircleAlarmIds(this).contains(alarm.id) && alarm.isActive) {
                    val circleIntent = Intent(this, CircleAlarmActivity::class.java).apply {
                        putExtra(CircleAlarmActivity.EXTRA_ALARM_ID, alarm.id)
                    }
                    TransitionHelper.startActivitySmooth(this, circleIntent)
                } else {
                    openQuickEditSheet(alarm)
                }
            },
            onNavigateClick = { alarm ->
                startNavigateWithAlertSetup(alarm)
            },
            onMoreClick = { anchor, alarm ->
                showAlarmOverflowMenu(anchor, alarm)
            }
        )
        alarmAdapter.updateCircleAlarmIds(CircleAlarmPreferences.getCircleAlarmIds(this))

        binding.rvAlarmsPage.apply {
            layoutManager = LinearLayoutManager(this@AlarmsActivity)
            adapter = alarmAdapter
            itemAnimator = DefaultItemAnimator().apply {
                supportsChangeAnimations = false
                addDuration = 180L
                removeDuration = 180L
                moveDuration = 180L
            }
        }

        val swipeCallback = object : ItemTouchHelper.SimpleCallback(
            0,
            ItemTouchHelper.START
        ) {
            private val deleteBgPaint = android.graphics.Paint().apply {
                color = ContextCompat.getColor(this@AlarmsActivity, R.color.accent_rose)
            }
            private val deleteIcon = ContextCompat.getDrawable(this@AlarmsActivity, R.drawable.ic_delete)?.mutate()?.apply {
                setTint(android.graphics.Color.WHITE)
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean = false

            override fun onChildDraw(
                c: android.graphics.Canvas,
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean
            ) {
                val itemView = viewHolder.itemView
                if (kotlin.math.abs(dX) > 4f) {
                    val corner = 20f * resources.displayMetrics.density
                    val rect = if (dX > 0f) {
                        android.graphics.RectF(
                            itemView.left.toFloat(),
                            itemView.top.toFloat(),
                            itemView.left + dX,
                            itemView.bottom.toFloat()
                        )
                    } else {
                        android.graphics.RectF(
                            itemView.right + dX,
                            itemView.top.toFloat(),
                            itemView.right.toFloat(),
                            itemView.bottom.toFloat()
                        )
                    }
                    c.drawRoundRect(rect, corner, corner, deleteBgPaint)
                    deleteIcon?.let { drawable ->
                        val size = (24f * resources.displayMetrics.density).toInt()
                        val margin = (20f * resources.displayMetrics.density).toInt()
                        val cy = (itemView.top + itemView.bottom) / 2
                        val top = cy - size / 2
                        val bottom = cy + size / 2
                        if (dX > 0f) {
                            drawable.setBounds(itemView.left + margin, top, itemView.left + margin + size, bottom)
                        } else {
                            drawable.setBounds(itemView.right - margin - size, top, itemView.right - margin, bottom)
                        }
                        drawable.draw(c)
                    }
                }
                super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val pos = viewHolder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return
                val alarm = alarmAdapter.currentList.getOrNull(pos) ?: return
                deleteAlarmWithUndo(alarm)
            }
        }
        ItemTouchHelper(swipeCallback).attachToRecyclerView(binding.rvAlarmsPage)
    }

    private fun setupControls() {
        binding.btnAlarmsBack.setOnClickListener { TransitionHelper.finishSmooth(this) }
        binding.fabAlarmsPageNew.setOnClickListener { openMapPicker() }
        TransitionHelper.attachLuxuryPressFeedback(binding.btnAlarmsBack)
        TransitionHelper.attachLuxuryPressFeedback(binding.fabAlarmsPageNew)

        binding.chipGroupAlarmFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull()
            when {
                checkedId == R.id.chipFilterAll -> {
                    activeFilter = AlarmFilter.ALL
                    selectedCustomListName = null
                }
                checkedId == R.id.chipFilterFavorites -> {
                    activeFilter = AlarmFilter.FAVORITES
                    selectedCustomListName = null
                }
                checkedId == R.id.chipFilterCircle -> {
                    activeFilter = AlarmFilter.CIRCLE
                    selectedCustomListName = null
                }
                checkedId == R.id.chipFilterAlarms -> {
                    activeFilter = AlarmFilter.ALARMS
                    selectedCustomListName = null
                }
                checkedId != null && dynamicListChipIds.containsKey(checkedId) -> {
                    activeFilter = AlarmFilter.CUSTOM_LIST
                    selectedCustomListName = dynamicListChipIds[checkedId]
                }
                else -> {
                    activeFilter = AlarmFilter.ALL
                    selectedCustomListName = null
                }
            }
            renderFilteredList(lastState)
        }
    }

    private fun observeUiState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState
                    .distinctUntilChangedBy { it.alarms }
                    .collect { state ->
                        lastState = state
                        renderState(state)
                    }
            }
        }
    }

    private fun renderState(state: DashboardUiState) {
        alarmAdapter.updateCircleAlarmIds(CircleAlarmPreferences.getCircleAlarmIds(this))
        syncCustomListFilterChips(state.alarms)
        renderFilteredList(state)
    }

    private fun syncCustomListFilterChips(alarms: List<GeoAlarmEntity>) {
        val listNames = alarms
            .mapNotNull { it.customListName.trim().takeIf(String::isNotEmpty) }
            .distinctBy { it.lowercase() }
        val existingNames = dynamicListChipIds.values.toList()
        if (existingNames == listNames) return

        dynamicListChipIds.keys.toList().forEach { chipId ->
            binding.chipGroupAlarmFilter.findViewById<View>(chipId)?.let {
                binding.chipGroupAlarmFilter.removeView(it)
            }
        }
        dynamicListChipIds.clear()

        var restoredCheckedId: Int? = null
        listNames.forEach { name ->
            val chipId = View.generateViewId()
            val chip = Chip(this).apply {
                id = chipId
                text = name
                isCheckable = true
                isClickable = true
            }
            binding.chipGroupAlarmFilter.addView(chip)
            dynamicListChipIds[chipId] = name
            if (activeFilter == AlarmFilter.CUSTOM_LIST &&
                selectedCustomListName.equals(name, ignoreCase = true)
            ) {
                restoredCheckedId = chipId
            }
        }

        if (activeFilter == AlarmFilter.CUSTOM_LIST) {
            val restoredId = restoredCheckedId
            if (restoredId != null) {
                binding.chipGroupAlarmFilter.check(restoredId)
            } else {
                activeFilter = AlarmFilter.ALL
                selectedCustomListName = null
                binding.chipGroupAlarmFilter.check(R.id.chipFilterAll)
            }
        }
    }

    private fun renderFilteredList(state: DashboardUiState) {
        val circleIds = CircleAlarmPreferences.getCircleAlarmIds(this)
        val filtered = when (activeFilter) {
            AlarmFilter.ALL -> state.alarms
            AlarmFilter.FAVORITES -> state.alarms.filter { it.isFavorite }
            AlarmFilter.CIRCLE -> state.alarms.filter { circleIds.contains(it.id) }
            AlarmFilter.ALARMS -> state.alarms.filter { it.isActive }
            AlarmFilter.CUSTOM_LIST -> {
                val targetList = selectedCustomListName.orEmpty()
                state.alarms.filter { it.customListName.trim().equals(targetList, ignoreCase = true) }
            }
        }
        alarmAdapter.submitList(filtered)
        val isEmpty = filtered.isEmpty()
        binding.emptyAlarmsScroll.visibility = if (isEmpty) View.VISIBLE else View.GONE
        binding.emptyAlarmsCard.visibility = if (isEmpty) View.VISIBLE else View.GONE
        binding.tvAlarmsPageActiveCount.text =
            getString(R.string.status_active_count, state.activeCount)

        if (state.activeCount > 0) {
            binding.tvAlarmsPageActiveCount.setBackgroundResource(R.drawable.bg_pill_mint_solid)
            binding.tvAlarmsPageActiveCount.setTextColor(
                ContextCompat.getColor(this, R.color.text_on_accent)
            )
        } else {
            binding.tvAlarmsPageActiveCount.setBackgroundResource(R.drawable.bg_luxury_glass_pill)
            binding.tvAlarmsPageActiveCount.setTextColor(
                ContextCompat.getColor(this, R.color.text_secondary)
            )
        }
    }

    private fun startNavigateWithAlertSetup(alarm: GeoAlarmEntity) {
        val openAlertSheet = {
            TripAlertSettingsSheet(
                context = this,
                destinationTitle = alarm.title,
                initialRadiusMeters = alarm.radiusMeters,
                initialAlertEnabled = true,
                initialVibrateEnabled = alarm.vibrateEnabled,
                initialRingtoneUri = alarm.ringtoneUri,
                initialRingtoneTitle = alarm.ringtoneTitle,
                onConfirmStart = { selection ->
                    commitNavigationWithSelection(alarm, selection)
                }
            ).show()
        }

        openAlertSheet()
    }

    private fun commitNavigationWithSelection(alarm: GeoAlarmEntity, selection: TripAlertSelection) {
        if (selection.alertEnabled) {
            if (!PermissionHelper.hasTrackingLocation(this)) {
                pendingNavAlarm = alarm
                pendingNavAlertSelection = selection
                fineLocationLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
                return
            }
            val updated = alarm.copy(
                radiusMeters = selection.radiusMeters,
                isActive = true,
                vibrateEnabled = selection.vibrateEnabled,
                ringtoneUri = selection.ringtoneUri,
                ringtoneTitle = selection.ringtoneTitle,
                lastDistanceMeters = null,
                snoozedUntilMs = 0L
            )
            viewModel.updateAlarmInline(updated) { hasActive ->
                if (isDestroyed || isFinishing) return@updateAlarmInline
                if (hasActive) {
                    PinWakeService.startOrSync(this)
                }
                val startNav: () -> Unit = {
                    if (!isDestroyed && !isFinishing) {
                        NavigationAssistHelper.launchTurnByTurnNavigation(
                            context = this,
                            latitude = updated.latitude,
                            longitude = updated.longitude,
                            label = updated.title,
                            alarmId = updated.id,
                            radiusMeters = selection.radiusMeters
                        )
                    }
                }
                if (!PermissionHelper.hasNotificationPermission(this) &&
                    android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU
                ) {
                    pendingPostNotificationNav = startNav
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    startNav()
                }
            }
        } else {
            if (alarm.isActive) {
                CircleAlarmPreferences.clearActiveCircleAlarmIdIfMatches(this, alarm.id)
                viewModel.setAlarmActive(alarm, false) { hasActive ->
                    if (isDestroyed || isFinishing) return@setAlarmActive
                    if (!hasActive) {
                        PinWakeService.stopTracking(this)
                    } else {
                        PinWakeService.startOrSync(this)
                    }
                    launchNavigationOnly(alarm, selection.radiusMeters)
                }
            } else {
                launchNavigationOnly(alarm, selection.radiusMeters)
            }
        }
    }

    private fun toggleAlarmActive(alarm: GeoAlarmEntity, enable: Boolean) {
        AppErrorLogger.recordBreadcrumb("Alarms", "toggleAlarmActive id=${alarm.id} enable=$enable")
        if (enable && !PermissionHelper.hasTrackingLocation(this)) {
            pendingToggleAlarm = alarm
            fineLocationLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
            return
        }
        commitToggleAlarmActive(alarm, enable)
    }

    private fun commitToggleAlarmActive(alarm: GeoAlarmEntity, enable: Boolean) {
        AppErrorLogger.recordEvent(
            tag = "Alarms",
            message = if (enable) "Alarm enabled (id=${alarm.id}, radius=${alarm.radiusMeters}m)" else "Alarm disabled (id=${alarm.id})"
        )
        if (!enable) {
            CircleAlarmPreferences.clearActiveCircleAlarmIdIfMatches(this, alarm.id)
        }
        viewModel.setAlarmActive(alarm, enable) { hasActive ->
            if (isDestroyed || isFinishing) return@setAlarmActive
            if (hasActive && PermissionHelper.hasTrackingLocation(this)) {
                PinWakeService.startOrSync(this)
            } else if (!hasActive) {
                PinWakeService.stopTracking(this)
            }
            val msgRes = if (enable) R.string.alarm_enabled_toast else R.string.alarm_disabled_toast
            Toast.makeText(this, getString(msgRes, alarm.title), Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchNavigationOnly(alarm: GeoAlarmEntity, radiusMeters: Int) {
        AppErrorLogger.recordEvent(
            tag = "NavLaunch",
            message = "Launch nav from Alarms (alarmId=${alarm.id}, radius=${radiusMeters}m)"
        )
        NavigationAssistHelper.launchTurnByTurnNavigation(
            context = this,
            latitude = alarm.latitude,
            longitude = alarm.longitude,
            label = alarm.title,
            alarmId = -1L,
            radiusMeters = radiusMeters
        )
    }

    private fun openQuickEditSheet(alarm: GeoAlarmEntity) {
        QuickEditAlarmSheet(
            context = this,
            alarm = alarm,
            onPickRingtone = { currentUri, onPicked ->
                ringtoneCallback = onPicked
                launchRingtonePicker(currentUri)
            },
            onReverseGeocode = { lat, lon, lang, onResult ->
                viewModel.reverseGeocodeCoordinate(lat, lon, lang, onResult)
            },
            onMoveOnMap = { target ->
                openMapPicker(
                    alarmId = target.id,
                    latOverride = target.latitude.takeIf { it != alarm.latitude },
                    lonOverride = target.longitude.takeIf { it != alarm.longitude },
                    draftAlarm = target
                )
            },
            onSave = { updated ->
                viewModel.updateAlarmInline(updated) { hasActive ->
                    if (isDestroyed || isFinishing) return@updateAlarmInline
                    if (hasActive && PermissionHelper.hasTrackingLocation(this)) {
                        PinWakeService.startOrSync(this)
                    } else if (!hasActive) {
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

    private fun launchRingtonePicker(currentUriString: String?) {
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

    private fun showAlarmOverflowMenu(anchor: View, alarm: GeoAlarmEntity) {
        val popup = PopupMenu(this, anchor)
        val toggleLabelRes = if (alarm.isActive) R.string.action_disable_alarm else R.string.action_enable_alarm
        popup.menu.add(0, 6, 0, getString(toggleLabelRes))
        popup.menu.add(0, 1, 1, getString(R.string.action_edit_on_map))
        popup.menu.add(0, 5, 2, getString(R.string.circle_alarm_title))
        popup.menu.add(0, 2, 3, getString(R.string.action_duplicate_alarm))
        popup.menu.add(0, 3, 4, getString(R.string.action_share_alarm))
        popup.menu.add(0, 4, 5, getString(R.string.action_delete_alarm))
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                6 -> toggleAlarmActive(alarm, !alarm.isActive)
                1 -> openMapPicker(alarmId = alarm.id)
                5 -> {
                    val circleIntent = Intent(this, CircleAlarmActivity::class.java).apply {
                        putExtra(CircleAlarmActivity.EXTRA_INITIAL_LAT, alarm.latitude)
                        putExtra(CircleAlarmActivity.EXTRA_INITIAL_LON, alarm.longitude)
                        putExtra(CircleAlarmActivity.EXTRA_INITIAL_TITLE, alarm.title)
                        putExtra(CircleAlarmActivity.EXTRA_INITIAL_RADIUS, alarm.radiusMeters)
                        if (CircleAlarmPreferences.getCircleAlarmIds(this@AlarmsActivity).contains(alarm.id)) {
                            putExtra(CircleAlarmActivity.EXTRA_ALARM_ID, alarm.id)
                        }
                    }
                    TransitionHelper.startActivitySmooth(this, circleIntent)
                }
                2 -> viewModel.duplicateAlarm(alarm) { copy ->
                    if (isDestroyed || isFinishing) return@duplicateAlarm
                    Toast.makeText(
                        this,
                        getString(R.string.alarm_duplicated_toast, copy.title),
                        Toast.LENGTH_SHORT
                    ).show()
                }
                3 -> ShareTripHelper.launchShareSheet(
                    context = this,
                    text = ShareTripHelper.buildAlarmShareText(this, alarm),
                    chooserTitle = getString(R.string.share_chooser_title)
                )
                4 -> deleteAlarmWithUndo(alarm)
            }
            true
        }
        popup.show()
    }

    private fun deleteAlarmWithUndo(alarm: GeoAlarmEntity) {
        val wasCircle = CircleAlarmPreferences.getCircleAlarmIds(this).contains(alarm.id)
        if (wasCircle) {
            CircleAlarmPreferences.markCircleAlarmId(this, alarm.id, false)
        }
        CircleAlarmPreferences.clearActiveCircleAlarmIdIfMatches(this, alarm.id)
        viewModel.deleteAlarm(alarm.id) { hasActive ->
            if (isDestroyed || isFinishing) return@deleteAlarm
            if (!hasActive) {
                PinWakeService.stopTracking(this)
            }
        }
        Snackbar.make(
            binding.rvAlarmsPage,
            getString(R.string.alarm_deleted_undo, alarm.title),
            Snackbar.LENGTH_LONG
        ).setAction(R.string.action_undo) {
            if (wasCircle) {
                CircleAlarmPreferences.markCircleAlarmId(this, alarm.id, true)
            }
            viewModel.restoreAlarm(alarm) { hasActive ->
                if (isDestroyed || isFinishing) return@restoreAlarm
                if (hasActive && PermissionHelper.hasTrackingLocation(this)) {
                    PinWakeService.startOrSync(this)
                }
            }
        }.show()
    }

    private fun openMapPicker(
        alarmId: Long = -1L,
        latOverride: Double? = null,
        lonOverride: Double? = null,
        draftAlarm: GeoAlarmEntity? = null
    ) {
        val intent = Intent(this, MapPickerActivity::class.java).apply {
            if (alarmId > 0L) putExtra(MapPickerActivity.EXTRA_ALARM_ID, alarmId)
            if (latOverride != null && lonOverride != null) {
                putExtra(MapPickerActivity.EXTRA_SHARED_LAT, latOverride)
                putExtra(MapPickerActivity.EXTRA_SHARED_LON, lonOverride)
            }
            if (draftAlarm != null) {
                putExtra(MapPickerActivity.EXTRA_OVERRIDE_TITLE, draftAlarm.title)
                putExtra(MapPickerActivity.EXTRA_OVERRIDE_RADIUS, draftAlarm.radiusMeters)
                putExtra(MapPickerActivity.EXTRA_OVERRIDE_CATEGORY, draftAlarm.favoriteCategory.name)
                putExtra(MapPickerActivity.EXTRA_OVERRIDE_VIBRATE, draftAlarm.vibrateEnabled)
                putExtra(MapPickerActivity.EXTRA_HAS_OVERRIDE_RINGTONE, true)
                putExtra(MapPickerActivity.EXTRA_OVERRIDE_RINGTONE_URI, draftAlarm.ringtoneUri)
                putExtra(MapPickerActivity.EXTRA_OVERRIDE_RINGTONE_TITLE, draftAlarm.ringtoneTitle)
                putExtra(MapPickerActivity.EXTRA_HAS_OVERRIDE_METADATA, true)
                putExtra(MapPickerActivity.EXTRA_OVERRIDE_NOTE, draftAlarm.note)
                putExtra(MapPickerActivity.EXTRA_OVERRIDE_LIST_NAME, draftAlarm.customListName)
                putExtra(MapPickerActivity.EXTRA_OVERRIDE_ICON_KEY, draftAlarm.customIconKey)
            }
            putExtra(MapPickerActivity.EXTRA_DEFAULT_CATEGORY, FavoriteCategory.NONE.name)
        }
        TransitionHelper.startActivitySmooth(this, intent)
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
            }
        )
    }
}
