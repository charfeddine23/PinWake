package com.example.ui.common

import android.content.Context
import android.media.RingtoneManager
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import com.example.R
import com.example.data.local.entity.FavoriteCategory
import com.example.data.local.entity.GeoAlarmEntity
import com.example.databinding.DialogQuickEditAlarmBinding
import com.example.util.GpsEnforcementHelper
import com.example.util.LanguageManager
import com.example.util.PermissionHelper
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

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

        binding.etQuickEditName.setText(alarm.title)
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
            val selectedCategory = currentSelectedCategory()
            dialog.dismiss()
            onMoveOnMap(
                alarm.copy(
                    title = enteredTitle,
                    address = workingAddress.ifBlank { enteredTitle },
                    latitude = workingLat,
                    longitude = workingLon,
                    radiusMeters = radiusController.radiusMeters,
                    favoriteCategory = selectedCategory,
                    isFavorite = selectedCategory != FavoriteCategory.NONE,
                    vibrateEnabled = binding.switchQuickEditVibrate.isChecked,
                    ringtoneUri = workingRingtoneUri,
                    ringtoneTitle = workingRingtoneTitle
                )
            )
        }

        binding.btnQuickEditSave.setOnClickListener {
            val enteredTitle = binding.etQuickEditName.text?.toString()?.trim().orEmpty()
            if (enteredTitle.isBlank()) {
                binding.etQuickEditName.error = context.getString(R.string.map_error_empty_title)
                return@setOnClickListener
            }
            val selectedCategory = currentSelectedCategory()
            val updated = alarm.copy(
                title = enteredTitle,
                address = workingAddress.ifBlank { enteredTitle },
                latitude = workingLat,
                longitude = workingLon,
                radiusMeters = radiusController.radiusMeters,
                favoriteCategory = selectedCategory,
                isFavorite = selectedCategory != FavoriteCategory.NONE,
                vibrateEnabled = binding.switchQuickEditVibrate.isChecked,
                ringtoneUri = workingRingtoneUri,
                ringtoneTitle = workingRingtoneTitle,
                updatedAt = System.currentTimeMillis()
            )
            dialog.dismiss()
            onSave(updated)
        }

        dialog.show()
    }

    private fun resolveRingtoneTitle(rawUri: String?): String {
        if (rawUri.isNullOrBlank()) return context.getString(R.string.ringtone_default_alarm)
        return runCatching {
            RingtoneManager.getRingtone(context, Uri.parse(rawUri))?.getTitle(context)
        }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: context.getString(R.string.ringtone_default_alarm)
    }
}
