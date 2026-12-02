package com.example.ui.settings

import android.annotation.SuppressLint
import android.content.Context
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.example.R
import com.example.databinding.DialogLiquidGlassLabBinding
import com.example.util.LiquidGlassOptics
import com.example.util.LiquidGlassPreset
import com.example.util.PreAlertPreferences
import com.example.util.TransitionHelper
import com.example.util.setupLiquidGlass
import com.example.util.updateLiquidGlassOptics
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.slider.Slider
import kotlin.math.roundToInt

/**
 * Interactive "Liquid Glass Lab" studio sheet with:
 * - Pinned draggable colorful preview at the top (never scrolls away while tuning)
 * - 1-tap Optical Presets (Natural, Thick Lens, Prism RGB, Silk Frost)
 * - 3 grouped tabs (AGSL Optics / Shape & Blur / Rim & Glow)
 * - Precision [-] / Slider / [+] steppers for fast one-handed adjustments
 */
object LiquidGlassLabSheet {

    @SuppressLint("ClickableViewAccessibility")
    fun show(
        context: Context,
        onOpticsChanged: (LiquidGlassOptics) -> Unit
    ): BottomSheetDialog {
        val binding = DialogLiquidGlassLabBinding.inflate(LayoutInflater.from(context))
        val dialog = BottomSheetDialog(context)
        dialog.setContentView(binding.root)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true

        var optics = PreAlertPreferences.getLiquidGlassOptics(context)
        var isSyncing = false

        binding.labPreviewGlassLens.setupLiquidGlass(
            blurTarget = binding.labPreviewBlurTarget,
            glassBackgroundRes = R.drawable.glass_card,
            fallbackBackgroundRes = R.drawable.bg_alarm_card_luxury_active,
            useDynamicCornerOutline = false,
            isPureBackdropLens = true,
            optics = optics
        )

        // Allow horizontal dragging across the preview to sweep colorful shapes under the glass corners
        var downX = 0f
        var startTranslation = 0f
        binding.labPreviewInteractiveHost.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    startTranslation = binding.labPreviewColorRibbon.translationX
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - downX
                    binding.labPreviewColorRibbon.translationX = (startTranslation + dx).coerceIn(-180f, 40f)
                    true
                }
                else -> false
            }
        }

        fun highlightTab(selected: TextView) {
            listOf(binding.tabLabOptics, binding.tabLabGeometry, binding.tabLabFinish).forEach { tab ->
                val isSelected = tab === selected
                if (isSelected) {
                    tab.setBackgroundResource(R.drawable.bg_luxury_glass_pill_active)
                    tab.setTextColor(ContextCompat.getColor(context, R.color.accent_emerald))
                } else {
                    tab.setBackgroundResource(R.drawable.bg_luxury_glass_pill)
                    tab.setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                }
            }
            binding.panelLabOptics.visibility = if (selected === binding.tabLabOptics) View.VISIBLE else View.GONE
            binding.panelLabGeometry.visibility = if (selected === binding.tabLabGeometry) View.VISIBLE else View.GONE
            binding.panelLabFinish.visibility = if (selected === binding.tabLabFinish) View.VISIBLE else View.GONE
        }

        fun highlightPresetChips(current: LiquidGlassOptics) {
            val map = listOf(
                binding.btnLabPresetNatural to LiquidGlassPreset.NATURAL,
                binding.btnLabPresetThick to LiquidGlassPreset.THICK_LENS,
                binding.btnLabPresetPrism to LiquidGlassPreset.PRISM_RGB,
                binding.btnLabPresetFrost to LiquidGlassPreset.SILK_FROST
            )
            map.forEach { (view, preset) ->
                val active = opticsRoughlyMatches(current, preset.optics)
                if (active) {
                    view.setBackgroundResource(R.drawable.bg_luxury_glass_pill_active)
                    view.setTextColor(ContextCompat.getColor(context, R.color.accent_emerald))
                } else {
                    view.setBackgroundResource(R.drawable.bg_luxury_glass_pill)
                    view.setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                }
            }
        }

        fun updateLabels(state: LiquidGlassOptics) {
            binding.tvLabValRefraction.text = context.getString(R.string.optics_val_percent, (state.refraction * 100f).roundToInt())
            binding.tvLabValEdgeFalloff.text = context.getString(R.string.optics_val_percent, (state.edgeFalloff * 100f).roundToInt())
            binding.tvLabValLensZoom.text = context.getString(R.string.optics_val_zoom, state.lensZoom)
            binding.tvLabValRefractionCurve.text = context.getString(R.string.optics_val_curve, state.refractionCurve)
            binding.tvLabValDispersion.text = context.getString(R.string.optics_val_percent, (state.dispersion * 100f).roundToInt())
            binding.tvLabValCornerRadius.text = context.getString(R.string.optics_val_dp, state.cornerRadiusDp.roundToInt())
            binding.tvLabValBlur.text = context.getString(R.string.optics_val_dp, state.blurIntensityDp.roundToInt())
            binding.tvLabValSpecularRim.text = context.getString(R.string.optics_val_percent, (state.specularRim * 100f).roundToInt())
            binding.tvLabValTintScrim.text = context.getString(R.string.optics_val_percent, (state.tintScrim * 100f).roundToInt())
            binding.tvLabValAccentGlow.text = context.getString(R.string.optics_val_percent, (state.accentGlow * 100f).roundToInt())
        }

        fun syncAllSliders(state: LiquidGlassOptics) {
            isSyncing = true
            binding.sliderLabRefraction.value = (state.refraction * 100f).roundToInt().toFloat().coerceIn(0f, 100f)
            binding.sliderLabEdgeFalloff.value = (state.edgeFalloff * 100f).roundToInt().toFloat().coerceIn(10f, 60f)
            binding.sliderLabLensZoom.value = (state.lensZoom * 100f).roundToInt().toFloat().coerceIn(90f, 115f)
            binding.sliderLabRefractionCurve.value = (state.refractionCurve * 10f).roundToInt().toFloat().coerceIn(10f, 40f)
            binding.sliderLabDispersion.value = (state.dispersion * 100f).roundToInt().toFloat().coerceIn(0f, 30f)
            binding.sliderLabCornerRadius.value = state.cornerRadiusDp.roundToInt().toFloat().coerceIn(8f, 40f)
            binding.sliderLabBlur.value = state.blurIntensityDp.roundToInt().toFloat().coerceIn(0f, 36f)
            binding.sliderLabSpecularRim.value = (state.specularRim * 100f).roundToInt().toFloat().coerceIn(0f, 100f)
            binding.sliderLabTintScrim.value = (state.tintScrim * 100f).roundToInt().toFloat().coerceIn(0f, 45f)
            binding.sliderLabAccentGlow.value = (state.accentGlow * 100f).roundToInt().toFloat().coerceIn(0f, 100f)
            isSyncing = false
            updateLabels(state)
            highlightPresetChips(state)
        }

        fun commit(updated: LiquidGlassOptics, syncSliders: Boolean = false) {
            optics = updated.clamped()
            PreAlertPreferences.setLiquidGlassOptics(context, optics)
            if (syncSliders) {
                syncAllSliders(optics)
            } else {
                updateLabels(optics)
                highlightPresetChips(optics)
            }
            binding.labPreviewGlassLens.updateLiquidGlassOptics(
                optics = optics,
                enabled = true,
                useDynamicCornerOutline = false,
                isPureBackdropLens = true
            )
            onOpticsChanged(optics)
        }

        fun bindControl(
            slider: Slider,
            decBtn: View,
            incBtn: View,
            stepDelta: Float,
            applyValue: (LiquidGlassOptics, Float) -> LiquidGlassOptics
        ) {
            slider.addOnChangeListener { _, value, fromUser ->
                if (!fromUser || isSyncing) return@addOnChangeListener
                commit(applyValue(optics, value))
            }
            decBtn.setOnClickListener {
                val next = (slider.value - stepDelta).coerceIn(slider.valueFrom, slider.valueTo)
                isSyncing = true
                slider.value = next
                isSyncing = false
                commit(applyValue(optics, next))
            }
            incBtn.setOnClickListener {
                val next = (slider.value + stepDelta).coerceIn(slider.valueFrom, slider.valueTo)
                isSyncing = true
                slider.value = next
                isSyncing = false
                commit(applyValue(optics, next))
            }
        }

        bindControl(binding.sliderLabRefraction, binding.btnDecRefraction, binding.btnIncRefraction, 5f) { s, v ->
            s.copy(refraction = v / 100f)
        }
        bindControl(binding.sliderLabEdgeFalloff, binding.btnDecEdgeFalloff, binding.btnIncEdgeFalloff, 2f) { s, v ->
            s.copy(edgeFalloff = v / 100f)
        }
        bindControl(binding.sliderLabLensZoom, binding.btnDecLensZoom, binding.btnIncLensZoom, 1f) { s, v ->
            s.copy(lensZoom = v / 100f)
        }
        bindControl(binding.sliderLabRefractionCurve, binding.btnDecRefractionCurve, binding.btnIncRefractionCurve, 1f) { s, v ->
            s.copy(refractionCurve = v / 10f)
        }
        bindControl(binding.sliderLabDispersion, binding.btnDecDispersion, binding.btnIncDispersion, 2f) { s, v ->
            s.copy(dispersion = v / 100f)
        }
        bindControl(binding.sliderLabCornerRadius, binding.btnDecCornerRadius, binding.btnIncCornerRadius, 2f) { s, v ->
            s.copy(cornerRadiusDp = v)
        }
        bindControl(binding.sliderLabBlur, binding.btnDecBlur, binding.btnIncBlur, 2f) { s, v ->
            s.copy(blurIntensityDp = v)
        }
        bindControl(binding.sliderLabSpecularRim, binding.btnDecSpecularRim, binding.btnIncSpecularRim, 5f) { s, v ->
            s.copy(specularRim = v / 100f)
        }
        bindControl(binding.sliderLabTintScrim, binding.btnDecTintScrim, binding.btnIncTintScrim, 2f) { s, v ->
            s.copy(tintScrim = v / 100f)
        }
        bindControl(binding.sliderLabAccentGlow, binding.btnDecAccentGlow, binding.btnIncAccentGlow, 5f) { s, v ->
            s.copy(accentGlow = v / 100f)
        }

        binding.btnLabPresetNatural.setOnClickListener { commit(LiquidGlassPreset.NATURAL.optics, syncSliders = true) }
        binding.btnLabPresetThick.setOnClickListener { commit(LiquidGlassPreset.THICK_LENS.optics, syncSliders = true) }
        binding.btnLabPresetPrism.setOnClickListener { commit(LiquidGlassPreset.PRISM_RGB.optics, syncSliders = true) }
        binding.btnLabPresetFrost.setOnClickListener { commit(LiquidGlassPreset.SILK_FROST.optics, syncSliders = true) }

        binding.tabLabOptics.setOnClickListener { highlightTab(binding.tabLabOptics) }
        binding.tabLabGeometry.setOnClickListener { highlightTab(binding.tabLabGeometry) }
        binding.tabLabFinish.setOnClickListener { highlightTab(binding.tabLabFinish) }

        binding.btnLabReset.setOnClickListener {
            val defaults = PreAlertPreferences.resetLiquidGlassOptics(context)
            commit(defaults, syncSliders = true)
            Toast.makeText(context, R.string.optics_reset_toast, Toast.LENGTH_SHORT).show()
        }
        binding.btnLabDone.setOnClickListener { dialog.dismiss() }

        listOf(
            binding.btnLabReset, binding.btnLabDone,
            binding.btnLabPresetNatural, binding.btnLabPresetThick, binding.btnLabPresetPrism, binding.btnLabPresetFrost,
            binding.tabLabOptics, binding.tabLabGeometry, binding.tabLabFinish
        ).forEach { TransitionHelper.attachLuxuryPressFeedback(it) }

        syncAllSliders(optics)
        highlightTab(binding.tabLabOptics)
        dialog.show()
        return dialog
    }

    fun opticsRoughlyMatches(a: LiquidGlassOptics, b: LiquidGlassOptics): Boolean {
        return kotlin.math.abs(a.cornerRadiusDp - b.cornerRadiusDp) < 0.5f &&
            kotlin.math.abs(a.blurIntensityDp - b.blurIntensityDp) < 0.5f &&
            kotlin.math.abs(a.refraction - b.refraction) < 0.01f &&
            kotlin.math.abs(a.edgeFalloff - b.edgeFalloff) < 0.01f &&
            kotlin.math.abs(a.lensZoom - b.lensZoom) < 0.005f &&
            kotlin.math.abs(a.refractionCurve - b.refractionCurve) < 0.05f &&
            kotlin.math.abs(a.dispersion - b.dispersion) < 0.01f
    }
}
