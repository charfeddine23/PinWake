package com.example.util.liquidglass

import android.graphics.Color
import kotlin.math.roundToInt

/**
 * Canonical constants for LiquidGlass surface colors, vibrancy, blur/resolution scaling,
 * refraction lens, chromatic aberration, highlights, shadows, floating bottom bar,
 * selection pill physics, and progressive top fade blur.
 */
object LiquidGlassSpec {

    // 2. Colors & Vibrancy
    const val VIBRANCY = 1.0f
    const val SATURATION = 1.0f + 0.5f * VIBRANCY // 1.5f
    const val SURFACE_OPACITY = 0.40f
    const val LIGHT_SURFACE_RGB = 0xFAFAFA
    const val DARK_SURFACE_RGB = 0x121212
    const val LIGHT_CONTENT_COLOR = 0xFF000000.toInt()
    const val DARK_CONTENT_COLOR = 0xFFFFFFFF.toInt()
    const val LIGHT_INDICATOR_OPACITY = 0.50f
    const val DARK_INDICATOR_OPACITY = 0.14f

    fun surfaceColor(isDark: Boolean): Int {
        val alpha = (SURFACE_OPACITY * 255f).roundToInt().coerceIn(0, 255)
        val rgb = if (isDark) DARK_SURFACE_RGB else LIGHT_SURFACE_RGB
        return Color.argb(alpha, (rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF)
    }

    fun contentColor(isDark: Boolean): Int =
        if (isDark) DARK_CONTENT_COLOR else LIGHT_CONTENT_COLOR

    fun indicatorColor(isDark: Boolean): Int {
        val opacity = if (isDark) DARK_INDICATOR_OPACITY else LIGHT_INDICATOR_OPACITY
        val alpha = (opacity * 255f).roundToInt().coerceIn(0, 255)
        return Color.argb(alpha, 255, 255, 255)
    }

    // 3. Blur & Resolution
    const val BLUR_RADIUS_DP = 8f
    const val GLASS_RESOLUTION_SCALE = 0.33f
    const val FROST_BLUR_RADIUS_DP = 16f
    const val FROST_RESOLUTION_SCALE = 0.25f

    fun blurRadiusPx(density: Float, performanceMode: Boolean): Float = if (performanceMode) {
        FROST_BLUR_RADIUS_DP * density * FROST_RESOLUTION_SCALE
    } else {
        BLUR_RADIUS_DP * density * GLASS_RESOLUTION_SCALE
    }

    fun resolutionScale(performanceMode: Boolean): Float =
        if (performanceMode) FROST_RESOLUTION_SCALE else GLASS_RESOLUTION_SCALE

    // 4. Refraction Lens & Chromatic Dispersion
    const val LENS_HEIGHT = 0.5f
    const val LENS_AMOUNT = 0.5f
    const val LENS_MAX_DP = 48f
    const val LENS_DEPTH_EFFECT = true
    const val LENS_CHROMATIC_ABERRATION = true
    const val SPECTRAL_SAMPLE_COUNT = 7

    fun effectiveLensHeightPx(density: Float): Float =
        (LENS_HEIGHT * LENS_MAX_DP) * density * GLASS_RESOLUTION_SCALE

    fun effectiveLensAmountPx(density: Float): Float =
        (LENS_AMOUNT * LENS_MAX_DP) * density * GLASS_RESOLUTION_SCALE

    // 5. Edges, Highlight & Shadow
    const val GLASS_EDGE_WIDTH_DP = 0.5f
    const val GLASS_EDGE_OPACITY = 0.10f
    val GLASS_EDGE_COLOR: Int = Color.argb((GLASS_EDGE_OPACITY * 255f).roundToInt(), 255, 255, 255)

    data class HighlightSpec(
        val widthDp: Float,
        val blurRadiusDp: Float,
        val color: Int,
        val borderAlpha: Float,
        val angleDegrees: Float,
        val falloff: Float,
        val usePlusBlend: Boolean
    ) {
        companion object {
            val Default = HighlightSpec(
                widthDp = 0.5f,
                blurRadiusDp = 0.25f, // width / 2
                color = Color.argb((0.50f * 255f).roundToInt(), 255, 255, 255),
                borderAlpha = 1.0f,
                angleDegrees = 45f,
                falloff = 1.0f,
                usePlusBlend = true
            )
        }
    }

    data class ShadowSpec(
        val radiusDp: Float,
        val offsetXDp: Float,
        val offsetYDp: Float,
        val color: Int
    ) {
        companion object {
            val Default = ShadowSpec(
                radiusDp = 24f,
                offsetXDp = 0f,
                offsetYDp = 4f,
                color = Color.argb((0.10f * 255f).roundToInt(), 0, 0, 0)
            )
            val Pill = ShadowSpec(
                radiusDp = 12f,
                offsetXDp = 0f,
                offsetYDp = 2f,
                color = Color.argb((0.30f * 255f).roundToInt(), 0, 0, 0)
            )
        }
    }

    // 6. GlassSelectionPill & FloatingBottomBar
    const val PILL_GROW_HEIGHT_DP = 9f
    const val PILL_LENS_HEIGHT_DP = 12f
    const val PILL_LENS_AMOUNT_DP = 14f
    const val PILL_CHROMATIC_ABERRATION = true

    // Spring Physics
    const val TRAVEL_STIFFNESS = 280.0f
    const val TRAVEL_DAMPING = 31.4f
    const val LIFT_STIFFNESS = 250.0f
    const val LIFT_DAMPING_X = 19.0f
    const val LIFT_DAMPING_Y = 22.1f
    const val MATERIAL_STIFFNESS = 1000.0f
    const val MATERIAL_DAMPING = 63.3f

    const val HANDOVER_START = 0.92f
    const val HANDOVER_TAU = 0.09f
    const val GLASS_RETURN_TAU = 0.05f
    const val FOLLOW_TAU = 0.05f
    const val SIGN_TAU = 0.25f

    // Squash & Stretch
    const val SAMPLE_WINDOW_S = 0.3f
    const val SENSITIVITY = 0.00007f
    const val MAX_DEFORMATION = 0.12f
    const val RESPONSE_TIME_S = 0.18f

    // Bottom Bar Geometry
    const val NAV_BAR_GUTTER_DP = 19f
    const val NAV_BAR_LIFT_DP = 6f
    const val GESTURE_BAR_FLOOR_DP = 15f
    const val PILL_INSET_DP = 4f
    const val TAB_VERTICAL_PADDING_DP = 6.5f
    const val TAB_ICON_SIZE_DP = 28f
    const val GLASS_SPRING_DAMPING_RATIO = 0.72f
    const val GLASS_SPRING_STIFFNESS = 320f
    const val STRETCH = 0.16f
    const val SQUASH = 0.5f

    // 7. Progressive Top Fade Blur
    const val TOP_BAR_CONTENT_HEIGHT_DP = 52f
    const val TOP_BAR_CONTENT_GAP_DP = 12f
    const val TOP_BLUR_MAX_DP = 24f
    const val TOP_FADE_RUN_DP = 16f
    const val FOOT_FADE_START = 0.60f
    const val FOOT_FADE_STOPS = 8
    const val TOP_BLUR_INPUT_SCALE = 0.33f
    const val TOP_BLUR_NOISE_FACTOR = 0.0f
    const val TOP_CONTROL_SIZE_DP = 44f
    const val ACTION_GAP_DP = 10f
    const val ACTION_EDGE_INSET_DP = 1.5f

    /**
     * Generates normalized vertical positions and EaseInOut opacity weights across 8 stops
     * beginning at [FOOT_FADE_START] (0.60).
     */
    fun topFadeStops(): List<Pair<Float, Float>> {
        val count = FOOT_FADE_STOPS.coerceAtLeast(2)
        return List(count) { index ->
            val t = index.toFloat() / (count - 1).toFloat()
            val pos = FOOT_FADE_START + (1.0f - FOOT_FADE_START) * t
            // Cubic EaseInOut fading from full blur (1.0) to clear (0.0)
            val eased = if (t < 0.5f) {
                4f * t * t * t
            } else {
                val inv = -2f * t + 2f
                1f - (inv * inv * inv) / 2f
            }
            pos to (1f - eased).coerceIn(0f, 1f)
        }
    }
}
