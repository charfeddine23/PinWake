package com.example.ui.history

import android.Manifest
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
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
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.PinWakeApplication
import com.example.R
import com.example.data.local.entity.GeoAlarmEntity
import com.example.data.local.entity.TripHistoryEntity
import com.example.data.local.entity.TripOutcome
import com.example.databinding.ActivityTripsHistoryBinding
import com.example.service.PinWakeService
import com.example.ui.common.TripAlertSelection
import com.example.ui.common.TripAlertSettingsSheet
import com.example.ui.dashboard.DashboardUiState
import com.example.ui.dashboard.DashboardViewModel
import com.example.ui.dashboard.HistoryListItem
import com.example.ui.dashboard.TripHistoryAdapter
import com.example.util.BottomNavHelper
import com.example.util.BottomNavTab
import com.example.util.GpsEnforcementHelper
import com.example.util.NavigationAssistHelper
import com.example.util.PermissionHelper
import com.example.util.ThemeManager
import com.example.util.TransitionHelper
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch
import java.util.Calendar

class TripsHistoryActivity : AppCompatActivity() {

    private enum class HistoryOutcomeFilter { ALL, ARRIVED, SNOOZED, CANCELLED }

    private lateinit var binding: ActivityTripsHistoryBinding

    private val viewModel: DashboardViewModel by viewModels {
        val container = (application as PinWakeApplication).container
        DashboardViewModel.Factory(container.repository, container.apkUpdateManager)
    }

    private lateinit var historyAdapter: TripHistoryAdapter
    private var pendingTripNav: TripHistoryEntity? = null
    private var pendingTripSelection: TripAlertSelection? = null
    private var pendingNavigationLaunch: (() -> Unit)? = null
    private var isGpsDialogShowing = false
    private var activeFilter: HistoryOutcomeFilter = HistoryOutcomeFilter.ALL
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
        if (result.resultCode != RESULT_OK || callback == null) return@registerForActivityResult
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
        val trip = pendingTripNav
        val selection = pendingTripSelection
        pendingTripNav = null
        pendingTripSelection = null
        if (trip == null || selection == null) return@registerForActivityResult

        if (PermissionHelper.hasTrackingLocation(this)) {
            commitTripNavigation(trip, selection)
        } else {
            Toast.makeText(this, R.string.perm_location_needed_to_arm, Toast.LENGTH_LONG).show()
            launchTripNavigationOnly(trip, selection.radiusMeters)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityTripsHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val isDay = !ThemeManager.isNightModeActive(this)
        ThemeManager.applySystemBarIcons(
            this,
            isLightBackground = isDay,
            isLightNavBar = isDay
        )

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                TransitionHelper.finishSmooth(this@TripsHistoryActivity)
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
        if (GpsEnforcementHelper.isGpsProviderEnabled(this)) {
            pendingNavigationLaunch?.let { action ->
                pendingNavigationLaunch = null
                action()
            }
        } else {
            pendingNavigationLaunch = null
        }
    }

    private fun setupBottomNav() {
        BottomNavHelper.bind(
            activity = this,
            rootView = binding.root,
            activeTab = BottomNavTab.HISTORY
        )
    }

    private fun applyInsets() {
        val density = resources.displayMetrics.density
        val baseTopBarPad = binding.historyTopBar.paddingTop
        val baseListBottom = (88f * density).toInt()
        var currentTopInset = 0
        var currentBottomInset = 0

        fun updateListPadding() {
            val headerH = binding.historyHeaderContainer.height
            val minHeader = (176f * density).toInt() + currentTopInset
            val targetTop = maxOf(headerH, minHeader) + (8f * density).toInt()
            val targetBottom = baseListBottom + currentBottomInset
            if (binding.rvTripsHistoryPage.paddingTop != targetTop ||
                binding.rvTripsHistoryPage.paddingBottom != targetBottom
            ) {
                binding.rvTripsHistoryPage.updatePadding(
                    top = targetTop,
                    bottom = targetBottom
                )
            }
        }

        binding.historyHeaderContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateListPadding()
        }

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootTripsHistory) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            currentTopInset = sysBars.top
            currentBottomInset = sysBars.bottom

            binding.historyTopBar.updatePadding(top = baseTopBarPad + sysBars.top)

            BottomNavHelper.applyBottomInset(binding.root, sysBars.bottom)

            updateListPadding()
            insets
        }
    }

    private fun setupRecyclerView() {
        historyAdapter = TripHistoryAdapter(
            onReplayClick = { trip -> replayTrip(trip) },
            onMoreClick = { anchor, trip -> showTripOverflowMenu(anchor, trip) }
        )

        binding.rvTripsHistoryPage.apply {
            layoutManager = LinearLayoutManager(this@TripsHistoryActivity)
            adapter = historyAdapter
        }

        val swipeCallback = object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.START) {
            private val deleteBgPaint = android.graphics.Paint().apply {
                color = ContextCompat.getColor(this@TripsHistoryActivity, R.color.accent_rose)
            }
            private val deleteIcon = ContextCompat.getDrawable(this@TripsHistoryActivity, R.drawable.ic_delete)?.mutate()?.apply {
                setTint(android.graphics.Color.WHITE)
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean = false

            override fun getSwipeDirs(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder
            ): Int {
                return if (viewHolder is TripHistoryAdapter.HistoryViewHolder) {
                    super.getSwipeDirs(recyclerView, viewHolder)
                } else {
                    0
                }
            }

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
                val row = historyAdapter.currentList.getOrNull(pos) as? HistoryListItem.TripRow ?: return
                deleteTripWithUndo(row.trip)
            }
        }
        ItemTouchHelper(swipeCallback).attachToRecyclerView(binding.rvTripsHistoryPage)
    }

    private fun setupControls() {
        binding.btnHistoryBack.setOnClickListener { TransitionHelper.finishSmooth(this) }
        binding.btnHistoryClearAll.setOnClickListener {
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.dialog_clear_history_title)
                .setMessage(R.string.dialog_clear_history_message)
                .setPositiveButton(R.string.action_confirm_clear) { _, _ ->
                    viewModel.clearHistory()
                    Toast.makeText(this, R.string.settings_history_cleared_toast, Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        TransitionHelper.attachLuxuryPressFeedback(binding.btnHistoryBack)
        TransitionHelper.attachLuxuryPressFeedback(binding.btnHistoryClearAll)

        binding.chipGroupHistoryFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            activeFilter = when (checkedIds.firstOrNull()) {
                R.id.chipHistoryAll -> HistoryOutcomeFilter.ALL
                R.id.chipHistoryArrived -> HistoryOutcomeFilter.ARRIVED
                R.id.chipHistorySnoozed -> HistoryOutcomeFilter.SNOOZED
                R.id.chipHistoryCancelled -> HistoryOutcomeFilter.CANCELLED
                else -> HistoryOutcomeFilter.ALL
            }
            renderState(lastState)
        }
    }

    private fun observeUiState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    lastState = state
                    renderState(state)
                }
            }
        }
    }

    private fun renderState(state: DashboardUiState) {
        val allTrips = state.recentTrips
        binding.tvHistoryInsightsTotal.text = getString(R.string.history_insights_total, allTrips.size)
        val topDest = allTrips
            .groupingBy { it.alarmTitle }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key
        binding.tvHistoryInsightsTopDest.text = if (topDest != null) {
            getString(R.string.history_insights_top_dest, topDest)
        } else {
            getString(R.string.history_insights_none)
        }

        val filtered = when (activeFilter) {
            HistoryOutcomeFilter.ALL -> allTrips
            HistoryOutcomeFilter.ARRIVED -> allTrips.filter { it.outcome == TripOutcome.ARRIVED }
            HistoryOutcomeFilter.SNOOZED -> allTrips.filter { it.outcome == TripOutcome.SNOOZED }
            HistoryOutcomeFilter.CANCELLED -> allTrips.filter { it.outcome == TripOutcome.CANCELLED }
        }
        val grouped = groupTripsByRecency(filtered)
        historyAdapter.submitList(grouped)

        val isAllEmpty = allTrips.isEmpty()
        binding.emptyHistoryCard.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        binding.btnHistoryClearAll.visibility = if (isAllEmpty) View.GONE else View.VISIBLE
    }

    private fun replayTrip(trip: TripHistoryEntity) {
        TripAlertSettingsSheet(
            context = this,
            destinationTitle = trip.alarmTitle,
            initialRadiusMeters = trip.radiusMeters.coerceIn(5, 20000),
            initialAlertEnabled = true,
            onPickRingtone = { currentUri, onPicked ->
                ringtoneCallback = onPicked
                launchRingtonePicker(currentUri)
            },
            onConfirmStart = { selection ->
                commitTripNavigation(trip, selection)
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

    private fun commitTripNavigation(trip: TripHistoryEntity, selection: TripAlertSelection) {
        if (selection.alertEnabled) {
            if (!PermissionHelper.hasTrackingLocation(this)) {
                pendingTripNav = trip
                pendingTripSelection = selection
                fineLocationLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
                return
            }
            viewModel.prepareTripNavigationAlarm(
                trip = trip,
                radiusMeters = selection.radiusMeters,
                vibrateEnabled = selection.vibrateEnabled,
                ringtoneUri = selection.ringtoneUri,
                ringtoneTitle = selection.ringtoneTitle
            ) { armedAlarm ->
                if (isDestroyed || isFinishing) return@prepareTripNavigationAlarm
                PinWakeService.startOrSync(this)
                val startNav: () -> Unit = {
                    NavigationAssistHelper.launchTurnByTurnNavigation(
                        context = this,
                        latitude = armedAlarm.latitude,
                        longitude = armedAlarm.longitude,
                        label = armedAlarm.title,
                        alarmId = armedAlarm.id,
                        radiusMeters = selection.radiusMeters
                    )
                }
                if (!PermissionHelper.hasNotificationPermission(this) &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ) {
                    pendingPostNotificationNav = startNav
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    startNav()
                }
            }
        } else {
            launchTripNavigationOnly(trip, selection.radiusMeters)
        }
    }

    private fun launchTripNavigationOnly(trip: TripHistoryEntity, radiusMeters: Int) {
        NavigationAssistHelper.launchTurnByTurnNavigation(
            context = this,
            latitude = trip.latitude,
            longitude = trip.longitude,
            label = trip.alarmTitle,
            alarmId = -1L,
            radiusMeters = radiusMeters
        )
    }

    private fun showTripOverflowMenu(anchor: View, trip: TripHistoryEntity) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, getString(R.string.action_save_as_favorite))
        popup.menu.add(0, 2, 1, getString(R.string.action_delete_alarm))
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> viewModel.saveFavoriteFromTrip(trip) {
                    Toast.makeText(
                        this,
                        getString(R.string.trip_saved_favorite_toast, trip.alarmTitle),
                        Toast.LENGTH_SHORT
                    ).show()
                }
                2 -> deleteTripWithUndo(trip)
            }
            true
        }
        popup.show()
    }

    private fun deleteTripWithUndo(trip: TripHistoryEntity) {
        viewModel.deleteTrip(trip.id)
        Snackbar.make(
            binding.rvTripsHistoryPage,
            R.string.trip_deleted_undo,
            Snackbar.LENGTH_LONG
        ).setAction(R.string.action_undo) {
            viewModel.restoreTrip(trip)
        }.show()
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
                pendingNavigationLaunch = null
            }
        )
    }

    companion object {
        fun groupTripsByRecency(
            trips: List<TripHistoryEntity>,
            nowMs: Long = System.currentTimeMillis()
        ): List<HistoryListItem> {
            if (trips.isEmpty()) return emptyList()

            val startOfToday = Calendar.getInstance().apply {
                timeInMillis = nowMs
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val startOfWeek = startOfToday - 6L * 24L * 60L * 60L * 1000L

            val today = mutableListOf<TripHistoryEntity>()
            val week = mutableListOf<TripHistoryEntity>()
            val earlier = mutableListOf<TripHistoryEntity>()

            trips.forEach { trip ->
                when {
                    trip.triggeredAt >= startOfToday -> today.add(trip)
                    trip.triggeredAt >= startOfWeek -> week.add(trip)
                    else -> earlier.add(trip)
                }
            }

            return buildList {
                if (today.isNotEmpty()) {
                    add(HistoryListItem.SectionHeader(R.string.history_section_today))
                    today.forEach { add(HistoryListItem.TripRow(it)) }
                }
                if (week.isNotEmpty()) {
                    add(HistoryListItem.SectionHeader(R.string.history_section_week))
                    week.forEach { add(HistoryListItem.TripRow(it)) }
                }
                if (earlier.isNotEmpty()) {
                    add(HistoryListItem.SectionHeader(R.string.history_section_earlier))
                    earlier.forEach { add(HistoryListItem.TripRow(it)) }
                }
            }
        }
    }
}
