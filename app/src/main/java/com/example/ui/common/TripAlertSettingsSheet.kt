package com.example.ui.common

import android.content.Context
import android.text.InputType
import android.view.LayoutInflater
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.example.R
import com.example.databinding.DialogTripAlertSettingsBinding
import com.example.util.DistanceFormatter
import com.example.util.TransitionHelper
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.roundToInt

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
    @Suppress("unused")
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
        var radiusMeters = SmartRadiusPickerController.clampAndSnap(initialRadiusMeters)
        var suppressSliderEvent = false

        val presetQuickViews: List<Pair<Int, TextView>> = listOf(
            500 to binding.chipTripAlert500m,
            1000 to binding.chipTripAlert1km,
            2000 to binding.chipTripAlert2km,
            5000 to binding.chipTripAlert5km,
            10000 to binding.chipTripAlert10km
        )

        fun renderState() {
            val activeText = ContextCompat.getColor(context, R.color.uber_blue)
            val inactiveText = ContextCompat.getColor(context, R.color.text_secondary)

            binding.tvTripAlertDistanceValue.text = if (alertEnabled) {
                DistanceFormatter.formatRadiusSliderValue(context, radiusMeters)
            } else {
                context.getString(R.string.trip_alert_preset_off)
            }

            binding.sliderTripAlertRadius.alpha = if (alertEnabled) 1f else 0.45f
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

        fun setDistance(meters: Int) {
            radiusMeters = SmartRadiusPickerController.clampAndSnap(meters)
            alertEnabled = true
            suppressSliderEvent = true
            binding.sliderTripAlertRadius.value = radiusMeters.toFloat()
            suppressSliderEvent = false
            renderState()
        }

        suppressSliderEvent = true
        binding.sliderTripAlertRadius.value = radiusMeters.toFloat()
        suppressSliderEvent = false

        binding.sliderTripAlertRadius.addOnChangeListener { _, value, fromUser ->
            if (suppressSliderEvent) return@addOnChangeListener
            radiusMeters = SmartRadiusPickerController.clampAndSnap(value.roundToInt())
            if (fromUser) {
                alertEnabled = true
            }
            renderState()
        }

        binding.tvTripAlertDistanceValue.setOnClickListener {
            val density = context.resources.displayMetrics.density
            val container = FrameLayout(context).apply {
                val padH = (20f * density).toInt()
                val padV = (8f * density).toInt()
                setPadding(padH, padV, padH, 0)
            }
            val input = EditText(context).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                hint = context.getString(R.string.radius_manual_hint)
                setText(String.format(java.util.Locale.getDefault(), "%d", radiusMeters))
                setSelection(text.length)
            }
            container.addView(input)

            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.radius_manual_dialog_title)
                .setView(container)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val entered = input.text?.toString()?.trim()?.toIntOrNull()
                    if (entered != null) {
                        setDistance(entered)
                    }
                }
                .show()
        }

        binding.chipTripAlertOff.setOnClickListener {
            alertEnabled = false
            renderState()
        }

        presetQuickViews.forEach { (preset, chip) ->
            chip.setOnClickListener {
                setDistance(preset)
            }
        }

        TransitionHelper.attachLuxuryPressFeedback(binding.btnStartTripNavigate)
        binding.btnStartTripNavigate.setOnClickListener {
            val selection = TripAlertSelection(
                alertEnabled = alertEnabled,
                radiusMeters = radiusMeters,
                vibrateEnabled = initialVibrateEnabled,
                ringtoneUri = initialRingtoneUri,
                ringtoneTitle = initialRingtoneTitle
            )
            dialog.dismiss()
            onConfirmStart(selection)
        }

        renderState()
        dialog.show()
    }
}
