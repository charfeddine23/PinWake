package com.example.ui.common

import android.content.Context
import android.content.res.ColorStateList
import android.media.RingtoneManager
import android.net.Uri
import android.view.Gravity
import android.view.LayoutInflater
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.example.R
import com.example.data.local.entity.FavoriteCategory
import com.example.data.local.entity.GeoAlarmEntity
import com.example.databinding.DialogQuickEditAlarmBinding
import com.example.util.CircleAlarmPreferences
import com.example.util.GpsEnforcementHelper
import com.example.util.LanguageManager
import com.example.util.PermissionHelper
import com.example.util.PlaceIconCatalog
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText

class QuickEditAlarmSheet(
    private val context: Context,
    private val alarm: GeoAlarmEntity,
    private val onPickRingtone: (currentUri: String?, onPicked: (uri: String?, title: String) -> Unit) -> Unit,
    private val onReverseGeocode: (lat: Double, lon: Double, lang: String, onResult: (String, String) -> Unit) -> Unit,
    private val onMoveOnMap: (GeoAlarmEntity) -> Unit,
    private val onSave: (GeoAlarmEntity) -> Unit
) {
    fun show() {
        val binding = DialogQuickEditAlarmBinding.inflate(LayoutInflater.from(context))
        val dialog = BottomSheetDialog(context)
        dialog.setContentView(binding.root)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true

        var workingLat = alarm.latitude
        var workingLon = alarm.longitude
        var workingAddress = alarm.address
        var workingRingtoneUri = alarm.ringtoneUri
        var workingRingtoneTitle = alarm.ringtoneTitle
            ?.takeIf { it.isNotBlank() }
            ?: resolveRingtoneTitle(workingRingtoneUri)
        var selectedListName = alarm.customListName.trim()
        var selectedIconKey = alarm.customIconKey.trim().ifBlank {
            PlaceIconCatalog.defaultKeyForCategory(alarm.favoriteCategory)
        }

        binding.etQuickEditName.setText(alarm.title)
        binding.etQuickEditNote.setText(alarm.note)
        binding.tvQuickEditAddress.text = workingAddress
        binding.switchQuickEditVibrate.isChecked = alarm.vibrateEnabled
        binding.tvQuickEditRingtone.text = workingRingtoneTitle

        val checkedChipId = when (alarm.favoriteCategory) {
            FavoriteCategory.HOME -> R.id.chipEditHome
            FavoriteCategory.WORK -> R.id.chipEditWork
            FavoriteCategory.STATION -> R.id.chipEditStation
            FavoriteCategory.CUSTOM -> R.id.chipEditCustom
            FavoriteCategory.NONE -> R.id.chipEditNone
        }
        binding.chipGroupQuickEditCategory.check(checkedChipId)

        val listOptions = linkedSetOf(
            "",
            context.getString(R.string.lollipop_list_default),
            context.getString(R.string.lollipop_list_trips),
            context.getString(R.string.lollipop_list_food),
            context.getString(R.string.lollipop_list_shopping)
        )
        listOptions.addAll(CircleAlarmPreferences.getCustomListNames(context))
        if (selectedListName.isNotEmpty()) listOptions.add(selectedListName)

        val density = context.resources.displayMetrics.density
        val activeBlue = ContextCompat.getColor(context, R.color.uber_blue)
        val inactiveText = ContextCompat.getColor(context, R.color.text_secondary)

        fun renderListChips() {
            binding.rowQuickEditListChips.removeAllViews()
            listOptions.forEach { name ->
                val isSelected = name.equals(selectedListName, ignoreCase = true)
                val label = name.ifBlank { context.getString(R.string.fav_none) }
                val chip = TextView(context).apply {
                    text = label
                    textSize = 12f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    gravity = Gravity.CENTER
                    minHeight = (48f * density).toInt()
                    setPadding((14f * density).toInt(), 0, (14f * density).toInt(), 0)
                    setBackgroundResource(
                        if (isSelected) R.drawable.bg_badge_cyan else R.drawable.bg_luxury_glass_pill
                    )
                    setTextColor(if (isSelected) activeBlue else inactiveText)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        (48f * density).toInt()
                    ).apply { marginEnd = (8f * density).toInt() }
                    setOnClickListener {
                        selectedListName = name
                        renderListChips()
                    }
                }
                binding.rowQuickEditListChips.addView(chip)
            }

            val newChip = TextView(context).apply {
                text = context.getString(R.string.lollipop_list_new)
                textSize = 12f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                minHeight = (48f * density).toInt()
                setPadding((14f * density).toInt(), 0, (14f * density).toInt(), 0)
                setBackgroundResource(R.drawable.bg_luxury_glass_pill)
                setTextColor(activeBlue)
                setOnClickListener {
                    promptNewListName { created ->
                        listOptions.add(created)
                        selectedListName = created
                        renderListChips()
                    }
                }
            }
            binding.rowQuickEditListChips.addView(newChip)
        }

        fun renderIconRow() {
            binding.rowQuickEditIcons.removeAllViews()
            PlaceIconCatalog.options.forEach { opt ->
                val isSelected = opt.key == selectedIconKey
                val itemBox = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    minimumWidth = (56f * density).toInt()
                    minimumHeight = (56f * density).toInt()
                    setPadding((8f * density).toInt(), (6f * density).toInt(), (8f * density).toInt(), (6f * density).toInt())
                    setBackgroundResource(
                        if (isSelected) R.drawable.bg_badge_cyan else R.drawable.bg_luxury_glass_pill
                    )
                    contentDescription = context.getString(opt.labelRes)
                    isClickable = true
                    isFocusable = true
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = (8f * density).toInt() }
                }
                val iconView = ImageView(context).apply {
                    val iconSize = (22f * density).toInt()
                    layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
                    setImageResource(opt.drawableRes)
                    imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, opt.tintColorRes))
                    importantForAccessibility = ImageView.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                val labelView = TextView(context).apply {
                    text = context.getString(opt.labelRes)
                    textSize = 10f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(if (isSelected) activeBlue else inactiveText)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (3f * density).toInt() }
                }
                itemBox.addView(iconView)
                itemBox.addView(labelView)
                itemBox.setOnClickListener {
                    selectedIconKey = opt.key
                    renderIconRow()
                }
                binding.rowQuickEditIcons.addView(itemBox)
            }
        }

        val radiusController = SmartRadiusPickerController(
            rootView = binding.includeQuickEditRadius.root,
            initialRadiusMeters = alarm.radiusMeters
        )

        binding.rowQuickEditRingtone.setOnClickListener {
            onPickRingtone(workingRingtoneUri) { uri, title ->
                workingRingtoneUri = uri
                workingRingtoneTitle = title.ifBlank {
                    context.getString(R.string.ringtone_default_alarm)
                }
                binding.tvQuickEditRingtone.text = workingRingtoneTitle
            }
        }

        binding.btnQuickEditUseGps.setOnClickListener {
            if (!PermissionHelper.hasTrackingLocation(context)) {
                Toast.makeText(context, R.string.perm_location_needed_to_arm, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val loc = GpsEnforcementHelper.getBestLocation(context)
            if (loc == null) {
                Toast.makeText(context, R.string.map_location_unavailable, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            workingLat = loc.latitude
            workingLon = loc.longitude
            workingAddress = context.getString(
                R.string.map_unknown_address,
                workingLat,
                workingLon
            )
            binding.tvQuickEditAddress.text = workingAddress
            Toast.makeText(context, R.string.quick_edit_gps_updated, Toast.LENGTH_SHORT).show()

            val lang = LanguageManager.getCurrentLanguageCode(context)
            onReverseGeocode(workingLat, workingLon, lang) { _, resolvedAddress ->
                if (resolvedAddress.isNotBlank()) {
                    workingAddress = resolvedAddress
                    binding.tvQuickEditAddress.text = resolvedAddress
                }
            }
        }

        fun currentSelectedCategory(): FavoriteCategory = when (binding.chipGroupQuickEditCategory.checkedChipId) {
            R.id.chipEditHome -> FavoriteCategory.HOME
            R.id.chipEditWork -> FavoriteCategory.WORK
            R.id.chipEditStation -> FavoriteCategory.STATION
            R.id.chipEditCustom -> FavoriteCategory.CUSTOM
            else -> FavoriteCategory.NONE
        }

        binding.btnQuickEditMoveMap.setOnClickListener {
            val enteredTitle = binding.etQuickEditName.text?.toString()?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: alarm.title
            val enteredNote = binding.etQuickEditNote.text?.toString()?.trim().orEmpty()
            val selectedCategory = currentSelectedCategory()
            val savedList = when {
                selectedListName.isBlank() -> ""
                CircleAlarmPreferences.isBuiltInDefaultListName(context, selectedListName) -> selectedListName.trim()
                else -> CircleAlarmPreferences.addCustomListName(context, selectedListName).ifBlank { selectedListName.trim() }
            }
            dialog.dismiss()
            onMoveOnMap(
                alarm.copy(
                    title = enteredTitle,
                    address = workingAddress.ifBlank { enteredTitle },
                    latitude = workingLat,
                    longitude = workingLon,
                    radiusMeters = radiusController.radiusMeters,
                    favoriteCategory = selectedCategory,
                    isFavorite = selectedCategory != FavoriteCategory.NONE || savedList.isNotBlank(),
                    vibrateEnabled = binding.switchQuickEditVibrate.isChecked,
                    ringtoneUri = workingRingtoneUri,
                    ringtoneTitle = workingRingtoneTitle,
                    note = enteredNote,
                    customListName = savedList,
                    customIconKey = selectedIconKey
                )
            )
        }

        binding.btnQuickEditSave.setOnClickListener {
            val enteredTitle = binding.etQuickEditName.text?.toString()?.trim().orEmpty()
            if (enteredTitle.isBlank()) {
                binding.etQuickEditName.error = context.getString(R.string.map_error_empty_title)
                return@setOnClickListener
            }
            val enteredNote = binding.etQuickEditNote.text?.toString()?.trim().orEmpty()
            val selectedCategory = currentSelectedCategory()
            val savedList = when {
                selectedListName.isBlank() -> ""
                CircleAlarmPreferences.isBuiltInDefaultListName(context, selectedListName) -> selectedListName.trim()
                else -> CircleAlarmPreferences.addCustomListName(context, selectedListName).ifBlank { selectedListName.trim() }
            }
            val updated = alarm.copy(
                title = enteredTitle,
                address = workingAddress.ifBlank { enteredTitle },
                latitude = workingLat,
                longitude = workingLon,
                radiusMeters = radiusController.radiusMeters,
                favoriteCategory = selectedCategory,
                isFavorite = selectedCategory != FavoriteCategory.NONE || savedList.isNotBlank(),
                vibrateEnabled = binding.switchQuickEditVibrate.isChecked,
                ringtoneUri = workingRingtoneUri,
                ringtoneTitle = workingRingtoneTitle,
                note = enteredNote,
                customListName = savedList,
                customIconKey = selectedIconKey,
                updatedAt = System.currentTimeMillis()
            )
            dialog.dismiss()
            onSave(updated)
        }

        renderListChips()
        renderIconRow()
        dialog.show()
    }

    private fun promptNewListName(onCreated: (String) -> Unit) {
        val container = LinearLayout(context).apply {
            val pad = (20f * context.resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
        }
        val input = TextInputEditText(context).apply {
            hint = context.getString(R.string.lollipop_new_list_hint)
            maxLines = 1
        }
        container.addView(
            input,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.lollipop_new_list_dialog_title)
            .setView(container)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.quick_assign_save) { _, _ ->
                val raw = input.text?.toString()?.trim().orEmpty()
                if (raw.isNotEmpty()) {
                    val saved = CircleAlarmPreferences.addCustomListName(context, raw)
                    if (saved.isNotEmpty()) onCreated(saved)
                }
            }
            .show()
    }

    private fun resolveRingtoneTitle(rawUri: String?): String {
        if (rawUri.isNullOrBlank()) return context.getString(R.string.ringtone_default_alarm)
        return runCatching {
            RingtoneManager.getRingtone(context, Uri.parse(rawUri))?.getTitle(context)
        }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: context.getString(R.string.ringtone_default_alarm)
    }
}
