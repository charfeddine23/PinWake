package com.example.ui.common

import android.content.Context
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.example.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import kotlin.math.roundToInt

class SmartRadiusPickerController(
    private val rootView: View,
    initialRadiusMeters: Int = 500,
    private val onRadiusChanged: (Int) -> Unit = {}
) {
    private val context: Context = rootView.context
    private val tvValue: TextView = rootView.findViewById(R.id.tvSmartRadiusValue)
    private val btnDecrease: ImageButton = rootView.findViewById(R.id.btnRadiusDecrease)
    private val btnIncrease: ImageButton = rootView.findViewById(R.id.btnRadiusIncrease)
    val slider: Slider = rootView.findViewById(R.id.sliderSmartRadius)

    private val presetChips: List<Pair<Int, TextView?>> = listOf(
        50 to rootView.findViewById(R.id.chipRadius50),
        150 to rootView.findViewById(R.id.chipRadius150),
        300 to rootView.findViewById(R.id.chipRadius300),
        500 to rootView.findViewById(R.id.chipRadius500),
        1000 to rootView.findViewById(R.id.chipRadius1000),
        2000 to rootView.findViewById(R.id.chipRadius2000),
        5000 to rootView.findViewById(R.id.chipRadius5000),
        10000 to rootView.findViewById(R.id.chipRadius10000)
    )

    var radiusMeters: Int = clampAndSnap(initialRadiusMeters)
        private set

    private var suppressSliderEvent = false

    init {
        presetChips.forEach { (preset, chip) ->
            chip?.setOnClickListener { setRadius(preset, notify = true) }
        }

        btnDecrease.setOnClickListener {
            val step = stepDeltaFor(radiusMeters, increasing = false)
            setRadius(radiusMeters - step, notify = true)
        }

        btnIncrease.setOnClickListener {
            val step = stepDeltaFor(radiusMeters, increasing = true)
            setRadius(radiusMeters + step, notify = true)
        }

        tvValue.setOnClickListener {
            showManualRadiusDialog()
        }

        slider.addOnChangeListener { _, value, fromUser ->
            if (suppressSliderEvent) return@addOnChangeListener
            val snapped = clampAndSnap(value.roundToInt())
            radiusMeters = snapped
            renderValueAndChips()
            if (fromUser) {
                onRadiusChanged(snapped)
            }
        }

        setRadius(initialRadiusMeters, notify = false)
    }

    fun setRadius(meters: Int, notify: Boolean = false) {
        val clamped = clampAndSnap(meters)
        radiusMeters = clamped
        suppressSliderEvent = true
        slider.value = clamped.toFloat()
        suppressSliderEvent = false
        renderValueAndChips()
        if (notify) {
            onRadiusChanged(clamped)
        }
    }

    private fun renderValueAndChips() {
        tvValue.text = formatRadiusLabel(radiusMeters)
        val activeColor = ContextCompat.getColor(context, R.color.uber_blue)
        val inactiveColor = ContextCompat.getColor(context, R.color.text_secondary)
        presetChips.forEach { (preset, chip) ->
            if (chip == null) return@forEach
            val selected = preset == radiusMeters
            chip.setBackgroundResource(
                if (selected) R.drawable.bg_badge_cyan else R.drawable.bg_luxury_glass_pill
            )
            chip.setTextColor(if (selected) activeColor else inactiveColor)
        }
    }

    private fun showManualRadiusDialog() {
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
                    setRadius(entered, notify = true)
                }
            }
            .show()
    }

    private fun formatRadiusLabel(meters: Int): String =
        if (meters < 1000) {
            context.getString(R.string.map_radius_value_m, meters)
        } else {
            context.getString(R.string.map_radius_value_km, meters / 1000f)
        }

    companion object {
        fun clampAndSnap(meters: Int): Int {
            val clamped = meters.coerceIn(5, 20000)
            return ((clamped / 5.0).roundToInt() * 5).coerceIn(5, 20000)
        }

        private fun stepDeltaFor(current: Int, increasing: Boolean): Int {
            return when {
                increasing && current < 50 -> 5
                !increasing && current <= 50 -> 5
                increasing && current < 200 -> 25
                !increasing && current <= 200 -> 25
                increasing && current < 1000 -> 50
                !increasing && current <= 1000 -> 50
                increasing && current < 2000 -> 100
                !increasing && current <= 2000 -> 100
                increasing && current < 5000 -> 500
                !increasing && current <= 5000 -> 500
                else -> 1000
            }
        }
    }
}
