package com.example.ui.common

import android.content.Context
import android.media.RingtoneManager
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.example.R
import com.example.databinding.DialogTripAlertSettingsBinding
import com.example.util.DistanceFormatter
import com.example.util.TransitionHelper
import com.google.android.material.bottomsheet.BottomSheetDialog

data class TripAlertSelection(
    val alertEnabled: Boolean,
    val radiusMeters: Int,
    val vibrateEnabled: Boolean,
    val ringtoneUri: String?,
    val ringtoneTitle: String?
)

class TripAlertSettingsSheet(
    private val context: Context,
    private val destinationTitle: String,
    private val initialRadiusMeters: Int = 1000,
    private val initialAlertEnabled: Boolean = true,
    private val initialVibrateEnabled: Boolean = true,
    private val initialRingtoneUri: String? = null,
    private val initialRingtoneTitle: String? = null,
    private val onPickRingtone: ((currentUri: String?, onPicked: (uri: String?, title: String) -> Unit) -> Unit)? = null,
    private val onConfirmStart: (TripAlertSelection) -> Unit
) {
    fun show() {
        val binding = DialogTripAlertSettingsBinding.inflate(LayoutInflater.from(context))
        val dialog = BottomSheetDialog(context)
        dialog.setContentView(binding.root)
        TransitionHelper.configureBottomSheetDialog(dialog)

        val cleanDest = destinationTitle.trim().ifBlank {
            context.getString(R.string.map_picker_top_title)
        }
        binding.tvTripAlertDestination.text = cleanDest

        var alertEnabled = initialAlertEnabled
        var workingRingtoneUri = initialRingtoneUri
        var workingRingtoneTitle = initialRingtoneTitle?.takeIf { it.isNotBlank() }
            ?: resolveRingtoneTitle(workingRingtoneUri)

        binding.switchTripAlertEnabled.isChecked = alertEnabled
        binding.switchTripAlertVibrate.isChecked = initialVibrateEnabled
        binding.tvTripAlertRingtone.text = workingRingtoneTitle

        val presetQuickViews: List<Pair<Int, TextView>> = listOf(
            500 to binding.chipTripAlert500m,
            1000 to binding.chipTripAlert1km,
            2000 to binding.chipTripAlert2km,
            5000 to binding.chipTripAlert5km,
            10000 to binding.chipTripAlert10km
        )

        var radiusController: SmartRadiusPickerController? = null

        fun renderState() {
            val radiusMeters = radiusController?.radiusMeters
                ?: SmartRadiusPickerController.clampAndSnap(initialRadiusMeters)
            val activeText = ContextCompat.getColor(context, R.color.uber_blue)
            val inactiveText = ContextCompat.getColor(context, R.color.text_secondary)

            binding.containerTripAlertControls.visibility =
                if (alertEnabled) View.VISIBLE else View.GONE
            binding.tvTripAlertSummary.text = if (alertEnabled) {
                val distLabel = DistanceFormatter.formatRadiusSliderValue(context, radiusMeters)
                context.getString(R.string.trip_alert_armed_info, distLabel, cleanDest)
            } else {
                context.getString(R.string.trip_alert_no_alert_info)
            }

            binding.chipTripAlertOff.setBackgroundResource(
                if (!alertEnabled) R.drawable.bg_badge_cyan else R.drawable.bg_luxury_glass_pill
            )
            binding.chipTripAlertOff.setTextColor(if (!alertEnabled) activeText else inactiveText)

            presetQuickViews.forEach { (preset, chip) ->
                val selected = alertEnabled && radiusMeters == preset
                chip.setBackgroundResource(
                    if (selected) R.drawable.bg_badge_cyan else R.drawable.bg_luxury_glass_pill
                )
                chip.setTextColor(if (selected) activeText else inactiveText)
            }
        }

        radiusController = SmartRadiusPickerController(
            rootView = binding.includeTripAlertRadius.root,
            initialRadiusMeters = initialRadiusMeters
        ) {
            if (!alertEnabled) {
                alertEnabled = true
                binding.switchTripAlertEnabled.isChecked = true
            }
            renderState()
        }

        binding.rowTripAlertToggle.setOnClickListener {
            binding.switchTripAlertEnabled.toggle()
        }

        binding.switchTripAlertEnabled.setOnCheckedChangeListener { _, isChecked ->
            alertEnabled = isChecked
            renderState()
        }

        binding.chipTripAlertOff.setOnClickListener {
            alertEnabled = false
            binding.switchTripAlertEnabled.isChecked = false
            renderState()
        }

        presetQuickViews.forEach { (preset, chip) ->
            chip.setOnClickListener {
                alertEnabled = true
                binding.switchTripAlertEnabled.isChecked = true
                radiusController.setRadius(preset, notify = false)
                renderState()
            }
        }

        if (onPickRingtone != null) {
            binding.rowTripAlertRingtone.setOnClickListener {
                onPickRingtone.invoke(workingRingtoneUri) { pickedUri, pickedTitle ->
                    workingRingtoneUri = pickedUri
                    workingRingtoneTitle = pickedTitle.ifBlank {
                        context.getString(R.string.ringtone_default_alarm)
                    }
                    binding.tvTripAlertRingtone.text = workingRingtoneTitle
                }
            }
        } else {
            binding.rowTripAlertRingtone.visibility = View.GONE
        }

        binding.rowTripAlertVibrate.setOnClickListener {
            binding.switchTripAlertVibrate.toggle()
        }

        TransitionHelper.attachLuxuryPressFeedback(binding.btnStartTripNavigate)
        binding.btnStartTripNavigate.setOnClickListener {
            val selection = TripAlertSelection(
                alertEnabled = alertEnabled,
                radiusMeters = radiusController.radiusMeters,
                vibrateEnabled = binding.switchTripAlertVibrate.isChecked,
                ringtoneUri = workingRingtoneUri,
                ringtoneTitle = workingRingtoneTitle
            )
            dialog.dismiss()
            onConfirmStart(selection)
        }

        renderState()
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
