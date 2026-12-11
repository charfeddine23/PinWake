package com.example.ui.history

import android.Manifest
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
import com.example.ui.dashboard.DashboardUiState
import com.example.ui.dashboard.DashboardViewModel
import com.example.ui.dashboard.HistoryListItem
import com.example.ui.dashboard.TripHistoryAdapter
import com.example.util.BottomNavHelper
import com.example.util.BottomNavTab
import com.example.util.GpsEnforcementHelper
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
    private var pendingArmAlarm: GeoAlarmEntity? = null
    private var isGpsDialogShowing = false
    private var activeFilter: HistoryOutcomeFilter = HistoryOutcomeFilter.ALL
    private var lastState: DashboardUiState = DashboardUiState()

    private val fineLocationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val pending = pendingArmAlarm
        pendingArmAlarm = null
        if (PermissionHelper.hasTrackingLocation(this)) {
            if (pending != null) {
                viewModel.setAlarmActive(pending, true) { hasActive ->
                    if (hasActive) {
                        PinWakeService.startOrSync(this)
                        if (!GpsEnforcementHelper.isGpsProviderEnabled(this)) {
                            showGpsEnablePromptIfNeeded(mandatory = true)
                        } else {
                            PermissionHelper.promptMandatoryBackgroundReadinessIfNeeded(this)
                        }
                        Toast.makeText(
                            this,
                            getString(R.string.trip_rearmed_toast, pending.title),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        } else if (pending != null) {
            Toast.makeText(this, R.string.perm_location_needed_to_arm, Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityTripsHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ThemeManager.applySystemBarIcons(
            this,
            isLightBackground = false,
            isLightNavBar = !ThemeManager.isNightModeActive(this)
        )

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                TransitionHelper.finishSmooth(this@TripsHistoryActivity)
            }
        })

        applyInsets()
        setupLiquidGlassUi()
        setupRecyclerView()
        setupControls()
        observeUiState()
    }

    override fun onResume() {
        super.onResume()
        ThemeManager.applySystemBarIcons(
            this,
            isLightBackground = false,
            isLightNavBar = !ThemeManager.isNightModeActive(this)
        )
        setupLiquidGlassUi()
    }

    private fun setupLiquidGlassUi() {
        BottomNavHelper.bind(
            activity = this,
            rootView = binding.root,
            blurTarget = binding.blurTargetHistory,
            activeTab = BottomNavTab.HISTORY
        )
    }

    private fun applyInsets() {
        val density = resources.displayMetrics.density
        val baseTopBarPad = binding.historyTopBar.paddingTop
        val baseListBottom = (104f * density).toInt()
        val baseDockBottom = (14f * density).toInt()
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

            binding.root.findViewById<View>(R.id.bottomNavDock)?.let { dock ->
                val dockParams = dock.layoutParams as? FrameLayout.LayoutParams
                val targetDockMargin = baseDockBottom + sysBars.bottom
                if (dockParams != null && dockParams.bottomMargin != targetDockMargin) {
                    dockParams.bottomMargin = targetDockMargin
                    dock.layoutParams = dockParams
                }
            }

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
        val hasPerm = PermissionHelper.hasTrackingLocation(this)
        viewModel.replayTrip(trip) { rearmedAlarm, hasActive ->
            if (isDestroyed || isFinishing) return@replayTrip
            if (!hasPerm) {
                viewModel.setAlarmActive(rearmedAlarm, false) {
                    pendingArmAlarm = rearmedAlarm
                    fineLocationLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        )
                    )
                }
                return@replayTrip
            }
            if (hasActive) {
                PinWakeService.startOrSync(this)
                if (!GpsEnforcementHelper.isGpsProviderEnabled(this)) {
                    showGpsEnablePromptIfNeeded(mandatory = true)
                } else {
                    PermissionHelper.promptMandatoryBackgroundReadinessIfNeeded(this)
                }
            }
            Toast.makeText(
                this,
                getString(R.string.trip_rearmed_toast, rearmedAlarm.title),
                Toast.LENGTH_SHORT
            ).show()
        }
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
            onDismissed = { isGpsDialogShowing = false }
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
