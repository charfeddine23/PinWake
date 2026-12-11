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
import com.example.ui.common.QuickEditAlarmSheet
import com.example.ui.dashboard.AlarmAdapter
import com.example.ui.dashboard.DashboardUiState
import com.example.ui.dashboard.DashboardViewModel
import com.example.ui.map.MapPickerActivity
import com.example.util.BottomNavHelper
import com.example.util.BottomNavTab
import com.example.util.GpsEnforcementHelper
import com.example.util.NavigationAssistHelper
import com.example.util.PermissionHelper
import com.example.util.ShareTripHelper
import com.example.util.ThemeManager
import com.example.util.TransitionHelper
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch

class AlarmsActivity : AppCompatActivity() {

    private enum class AlarmFilter { ALL, ARMED, FAVORITES }

    private lateinit var binding: ActivityAlarmsBinding

    private val viewModel: DashboardViewModel by viewModels {
        val container = (application as PinWakeApplication).container
        DashboardViewModel.Factory(container.repository, container.apkUpdateManager)
    }

    private lateinit var alarmAdapter: AlarmAdapter
    private var pendingArmAlarm: GeoAlarmEntity? = null
    private var isGpsDialogShowing = false
    private var activeFilter: AlarmFilter = AlarmFilter.ALL
    private var lastState: DashboardUiState = DashboardUiState()
    private var ringtoneCallback: ((uri: String?, title: String) -> Unit)? = null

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
                    }
                }
            }
        } else if (pending != null) {
            Toast.makeText(this, R.string.perm_location_needed_to_arm, Toast.LENGTH_LONG).show()
            alarmAdapter.notifyDataSetChanged()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityAlarmsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ThemeManager.applySystemBarIcons(
            this,
            isLightBackground = false,
            isLightNavBar = !ThemeManager.isNightModeActive(this)
        )

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                TransitionHelper.finishSmooth(this@AlarmsActivity)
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
            blurTarget = binding.blurTargetAlarms,
            activeTab = BottomNavTab.ALARMS,
            onPinNewClick = { openMapPicker() }
        )
    }

    private fun applyInsets() {
        val density = resources.displayMetrics.density
        val baseTopBarPad = binding.alarmsTopBar.paddingTop
        val baseListBottom = (168f * density).toInt()
        val baseFabBottom = (92f * density).toInt()
        val baseDockBottom = (14f * density).toInt()
        var currentTopInset = 0
        var currentBottomInset = 0

        fun updateListPadding() {
            val headerH = binding.alarmsHeaderContainer.height
            val minHeader = (128f * density).toInt() + currentTopInset
            val targetTop = maxOf(headerH, minHeader) + (8f * density).toInt()
            val targetBottom = baseListBottom + currentBottomInset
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

            binding.alarmsTopBar.updatePadding(top = baseTopBarPad + sysBars.top)

            val fabParams = binding.fabAlarmsPageNew.layoutParams as FrameLayout.LayoutParams
            val targetFabMargin = baseFabBottom + sysBars.bottom
            if (fabParams.bottomMargin != targetFabMargin) {
                fabParams.bottomMargin = targetFabMargin
                binding.fabAlarmsPageNew.layoutParams = fabParams
            }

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
        alarmAdapter = AlarmAdapter(
            onToggleActive = { alarm, active ->
                handleToggleAlarm(alarm, active)
            },
            onEditClick = { alarm ->
                openQuickEditSheet(alarm)
            },
            onNavigateClick = { alarm ->
                NavigationAssistHelper.launchTurnByTurnNavigation(
                    context = this,
                    latitude = alarm.latitude,
                    longitude = alarm.longitude,
                    label = alarm.title,
                    alarmId = alarm.id,
                    radiusMeters = alarm.radiusMeters
                )
            },
            onMoreClick = { anchor, alarm ->
                showAlarmOverflowMenu(anchor, alarm)
            }
        )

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
            ItemTouchHelper.START or ItemTouchHelper.END
        ) {
            private val deleteBgPaint = android.graphics.Paint().apply {
                color = ContextCompat.getColor(this@AlarmsActivity, R.color.accent_rose)
            }
            private val toggleBgPaint = android.graphics.Paint().apply {
                color = ContextCompat.getColor(this@AlarmsActivity, R.color.accent_emerald)
            }
            private val deleteIcon = ContextCompat.getDrawable(this@AlarmsActivity, R.drawable.ic_delete)?.mutate()?.apply {
                setTint(android.graphics.Color.WHITE)
            }
            private val toggleIcon = ContextCompat.getDrawable(this@AlarmsActivity, R.drawable.ic_alarm_bell)?.mutate()?.apply {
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
                    val isRtl = androidx.core.view.ViewCompat.getLayoutDirection(itemView) ==
                        androidx.core.view.ViewCompat.LAYOUT_DIRECTION_RTL
                    val isDeleteSwipe = if (isRtl) dX > 0f else dX < 0f
                    val paint = if (isDeleteSwipe) deleteBgPaint else toggleBgPaint
                    val icon = if (isDeleteSwipe) deleteIcon else toggleIcon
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
                    c.drawRoundRect(rect, corner, corner, paint)
                    icon?.let { drawable ->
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
                if (direction == ItemTouchHelper.START) {
                    deleteAlarmWithUndo(alarm)
                } else {
                    alarmAdapter.notifyItemChanged(pos)
                    handleToggleAlarm(alarm, !alarm.isActive)
                }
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
            activeFilter = when (checkedIds.firstOrNull()) {
                R.id.chipFilterArmed -> AlarmFilter.ARMED
                R.id.chipFilterFavorites -> AlarmFilter.FAVORITES
                else -> AlarmFilter.ALL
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
        val filtered = when (activeFilter) {
            AlarmFilter.ALL -> state.alarms
            AlarmFilter.ARMED -> state.alarms.filter { it.isActive }
            AlarmFilter.FAVORITES -> state.alarms.filter { it.isFavorite }
        }
        alarmAdapter.submitList(filtered)
        binding.emptyAlarmsCard.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        binding.tvAlarmsPageActiveCount.text =
            getString(R.string.status_active_count, state.activeCount)

        if (state.activeCount > 0) {
            binding.tvAlarmsPageActiveCount.setBackgroundResource(R.drawable.bg_pill_mint_solid)
            binding.tvAlarmsPageActiveCount.setTextColor(
                ContextCompat.getColor(this, R.color.text_on_accent)
            )
        } else {
            binding.tvAlarmsPageActiveCount.setBackgroundResource(R.drawable.bg_circle_translucent_white)
            binding.tvAlarmsPageActiveCount.setTextColor(
                ContextCompat.getColor(this, R.color.hero_text_on_violet)
            )
        }
    }

    private fun handleToggleAlarm(alarm: GeoAlarmEntity, active: Boolean) {
        if (active && !PermissionHelper.hasTrackingLocation(this)) {
            pendingArmAlarm = alarm
            alarmAdapter.notifyDataSetChanged()
            fineLocationLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
            return
        }
        viewModel.setAlarmActive(alarm, active) { hasActive ->
            if (hasActive && PermissionHelper.hasTrackingLocation(this)) {
                PinWakeService.startOrSync(this)
                if (active && !GpsEnforcementHelper.isGpsProviderEnabled(this)) {
                    showGpsEnablePromptIfNeeded(mandatory = true)
                } else if (active) {
                    PermissionHelper.promptMandatoryBackgroundReadinessIfNeeded(this)
                }
            } else if (!hasActive) {
                PinWakeService.stopTracking(this)
            }
        }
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
        popup.menu.add(0, 1, 0, getString(R.string.action_edit_on_map))
        popup.menu.add(0, 2, 1, getString(R.string.action_duplicate_alarm))
        popup.menu.add(0, 3, 2, getString(R.string.action_share_alarm))
        popup.menu.add(0, 4, 3, getString(R.string.action_delete_alarm))
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> openMapPicker(alarmId = alarm.id)
                2 -> viewModel.duplicateAlarm(alarm) { copy ->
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
        viewModel.deleteAlarm(alarm.id) { hasActive ->
            if (!hasActive) {
                PinWakeService.stopTracking(this)
            }
        }
        Snackbar.make(
            binding.rvAlarmsPage,
            getString(R.string.alarm_deleted_undo, alarm.title),
            Snackbar.LENGTH_LONG
        ).setAction(R.string.action_undo) {
            viewModel.restoreAlarm(alarm) { hasActive ->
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
            onDismissed = { isGpsDialogShowing = false }
        )
    }
}
