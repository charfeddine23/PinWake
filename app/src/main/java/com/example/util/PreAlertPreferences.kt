package com.example.util

import android.content.Context

data class LiquidGlassOptics(
    val cornerRadiusDp: Float = DEFAULT_CORNER_RADIUS_DP,
    val blurIntensityDp: Float = DEFAULT_BLUR_INTENSITY_DP,
    val refraction: Float = DEFAULT_REFRACTION,
    val specularRim: Float = DEFAULT_SPECULAR_RIM,
    val tintScrim: Float = DEFAULT_TINT_SCRIM,
    val accentGlow: Float = DEFAULT_ACCENT_GLOW,
    val edgeFalloff: Float = DEFAULT_EDGE_FALLOFF,
    val lensZoom: Float = DEFAULT_LENS_ZOOM,
    val refractionCurve: Float = DEFAULT_REFRACTION_CURVE,
    val dispersion: Float = DEFAULT_DISPERSION
) {
    fun clamped(): LiquidGlassOptics = copy(
        cornerRadiusDp = cornerRadiusDp.coerceIn(MIN_CORNER_RADIUS_DP, MAX_CORNER_RADIUS_DP),
        blurIntensityDp = blurIntensityDp.coerceIn(MIN_BLUR_INTENSITY_DP, MAX_BLUR_INTENSITY_DP),
        refraction = refraction.coerceIn(0f, 1f),
        specularRim = specularRim.coerceIn(0f, 1f),
        tintScrim = tintScrim.coerceIn(0f, MAX_TINT_SCRIM),
        accentGlow = accentGlow.coerceIn(0f, 1f),
        edgeFalloff = edgeFalloff.coerceIn(MIN_EDGE_FALLOFF, MAX_EDGE_FALLOFF),
        lensZoom = lensZoom.coerceIn(MIN_LENS_ZOOM, MAX_LENS_ZOOM),
        refractionCurve = refractionCurve.coerceIn(MIN_REFRACTION_CURVE, MAX_REFRACTION_CURVE),
        dispersion = dispersion.coerceIn(MIN_DISPERSION, MAX_DISPERSION)
    )

    companion object {
        const val MIN_CORNER_RADIUS_DP = 8f
        const val MAX_CORNER_RADIUS_DP = 40f
        const val DEFAULT_CORNER_RADIUS_DP = 24f

        const val MIN_BLUR_INTENSITY_DP = 0f
        const val MAX_BLUR_INTENSITY_DP = 36f
        const val DEFAULT_BLUR_INTENSITY_DP = 24f

        const val DEFAULT_REFRACTION = 0.55f
        const val DEFAULT_SPECULAR_RIM = 0.45f
        const val MAX_TINT_SCRIM = 0.45f
        const val DEFAULT_TINT_SCRIM = 0.16f
        const val DEFAULT_ACCENT_GLOW = 0.25f

        const val MIN_EDGE_FALLOFF = 0.10f
        const val MAX_EDGE_FALLOFF = 0.60f
        const val DEFAULT_EDGE_FALLOFF = 0.28f

        const val MIN_LENS_ZOOM = 0.90f
        const val MAX_LENS_ZOOM = 1.15f
        const val DEFAULT_LENS_ZOOM = 1.04f

        const val MIN_REFRACTION_CURVE = 1.0f
        const val MAX_REFRACTION_CURVE = 4.0f
        const val DEFAULT_REFRACTION_CURVE = 2.2f

        const val MIN_DISPERSION = 0.00f
        const val MAX_DISPERSION = 0.30f
        const val DEFAULT_DISPERSION = 0.08f
    }
}

enum class LiquidGlassPreset(val optics: LiquidGlassOptics) {
    NATURAL(LiquidGlassOptics()),
    THICK_LENS(
        LiquidGlassOptics(
            cornerRadiusDp = 28f,
            blurIntensityDp = 20f,
            refraction = 0.78f,
            specularRim = 0.62f,
            tintScrim = 0.14f,
            accentGlow = 0.22f,
            edgeFalloff = 0.36f,
            lensZoom = 1.12f,
            refractionCurve = 2.6f,
            dispersion = 0.10f
        )
    ),
    PRISM_RGB(
        LiquidGlassOptics(
            cornerRadiusDp = 26f,
            blurIntensityDp = 16f,
            refraction = 0.85f,
            specularRim = 0.72f,
            tintScrim = 0.12f,
            accentGlow = 0.38f,
            edgeFalloff = 0.42f,
            lensZoom = 1.07f,
            refractionCurve = 1.8f,
            dispersion = 0.26f
        )
    ),
    SILK_FROST(
        LiquidGlassOptics(
            cornerRadiusDp = 24f,
            blurIntensityDp = 32f,
            refraction = 0.32f,
            specularRim = 0.35f,
            tintScrim = 0.24f,
            accentGlow = 0.16f,
            edgeFalloff = 0.22f,
            lensZoom = 1.01f,
            refractionCurve = 2.8f,
            dispersion = 0.03f
        )
    )
}

object PreAlertPreferences {

    private const val PREFS_NAME = "pin_wake_prefs"
    private const val KEY_PRE_ALERT_METERS = "pre_alert_distance_meters"
    private const val KEY_FORCE_GPS_KEEP_ON = "force_gps_keep_on"
    private const val KEY_FORCE_SILENT_OVERRIDE = "force_silent_override"
    private const val KEY_NAV_ROUTE_LINE_ENABLED = "nav_route_line_enabled"
    private const val KEY_BATTERY_SAVER = "battery_saver_enabled"
    private const val KEY_LIQUID_GLASS_ENABLED = "liquid_glass_enabled"

    private const val KEY_GLASS_CORNER_RADIUS = "glass_optics_corner_radius"
    private const val KEY_GLASS_BLUR_INTENSITY = "glass_optics_blur_intensity"
    private const val KEY_GLASS_REFRACTION = "glass_optics_refraction"
    private const val KEY_GLASS_SPECULAR_RIM = "glass_optics_specular_rim"
    private const val KEY_GLASS_TINT_SCRIM = "glass_optics_tint_scrim"
    private const val KEY_GLASS_ACCENT_GLOW = "glass_optics_accent_glow"
    private const val KEY_GLASS_EDGE_FALLOFF = "glass_optics_edge_falloff"
    private const val KEY_GLASS_LENS_ZOOM = "glass_optics_lens_zoom"
    private const val KEY_GLASS_REFRACTION_CURVE = "glass_optics_refraction_curve"
    private const val KEY_GLASS_DISPERSION = "glass_optics_dispersion"

    const val PRE_ALERT_OFF = 0
    const val PRE_ALERT_300M = 300
    const val PRE_ALERT_500M = 500
    const val PRE_ALERT_1000M = 1000
    const val DEFAULT_PRE_ALERT_METERS = PRE_ALERT_300M

    val SUPPORTED_DISTANCES = setOf(
        PRE_ALERT_OFF,
        PRE_ALERT_300M,
        PRE_ALERT_500M,
        PRE_ALERT_1000M
    )

    fun getPreAlertDistanceMeters(context: Context): Int {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_PRE_ALERT_METERS, DEFAULT_PRE_ALERT_METERS)
        return normalizeDistance(raw)
    }

    fun setPreAlertDistanceMeters(context: Context, meters: Int) {
        val normalized = normalizeDistance(meters)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_PRE_ALERT_METERS, normalized)
            .apply()
    }

    fun isForcedGpsKeepOnEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_FORCE_GPS_KEEP_ON, true)
    }

    fun setForcedGpsKeepOnEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_FORCE_GPS_KEEP_ON, enabled)
            .apply()
    }

    fun isForceSilentOverrideEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_FORCE_SILENT_OVERRIDE, true)
    }

    fun setForceSilentOverrideEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_FORCE_SILENT_OVERRIDE, enabled)
            .apply()
    }

    fun isNavRouteLineEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_NAV_ROUTE_LINE_ENABLED, false)
    }

    fun setNavRouteLineEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_NAV_ROUTE_LINE_ENABLED, enabled)
            .apply()
    }

    fun isBatterySaverEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_BATTERY_SAVER, false)
    }

    fun setBatterySaverEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_BATTERY_SAVER, enabled)
            .apply()
    }

    fun isLiquidGlassEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_LIQUID_GLASS_ENABLED, true)
    }

    fun setLiquidGlassEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_LIQUID_GLASS_ENABLED, enabled)
            .apply()
    }

    fun getLiquidGlassOptics(context: Context): LiquidGlassOptics {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return LiquidGlassOptics(
            cornerRadiusDp = prefs.getFloat(KEY_GLASS_CORNER_RADIUS, LiquidGlassOptics.DEFAULT_CORNER_RADIUS_DP),
            blurIntensityDp = prefs.getFloat(KEY_GLASS_BLUR_INTENSITY, LiquidGlassOptics.DEFAULT_BLUR_INTENSITY_DP),
            refraction = prefs.getFloat(KEY_GLASS_REFRACTION, LiquidGlassOptics.DEFAULT_REFRACTION),
            specularRim = prefs.getFloat(KEY_GLASS_SPECULAR_RIM, LiquidGlassOptics.DEFAULT_SPECULAR_RIM),
            tintScrim = prefs.getFloat(KEY_GLASS_TINT_SCRIM, LiquidGlassOptics.DEFAULT_TINT_SCRIM),
            accentGlow = prefs.getFloat(KEY_GLASS_ACCENT_GLOW, LiquidGlassOptics.DEFAULT_ACCENT_GLOW),
            edgeFalloff = prefs.getFloat(KEY_GLASS_EDGE_FALLOFF, LiquidGlassOptics.DEFAULT_EDGE_FALLOFF),
            lensZoom = prefs.getFloat(KEY_GLASS_LENS_ZOOM, LiquidGlassOptics.DEFAULT_LENS_ZOOM),
            refractionCurve = prefs.getFloat(KEY_GLASS_REFRACTION_CURVE, LiquidGlassOptics.DEFAULT_REFRACTION_CURVE),
            dispersion = prefs.getFloat(KEY_GLASS_DISPERSION, LiquidGlassOptics.DEFAULT_DISPERSION)
        ).clamped()
    }

    fun setLiquidGlassOptics(context: Context, optics: LiquidGlassOptics) {
        val clamped = optics.clamped()
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_GLASS_CORNER_RADIUS, clamped.cornerRadiusDp)
            .putFloat(KEY_GLASS_BLUR_INTENSITY, clamped.blurIntensityDp)
            .putFloat(KEY_GLASS_REFRACTION, clamped.refraction)
            .putFloat(KEY_GLASS_SPECULAR_RIM, clamped.specularRim)
            .putFloat(KEY_GLASS_TINT_SCRIM, clamped.tintScrim)
            .putFloat(KEY_GLASS_ACCENT_GLOW, clamped.accentGlow)
            .putFloat(KEY_GLASS_EDGE_FALLOFF, clamped.edgeFalloff)
            .putFloat(KEY_GLASS_LENS_ZOOM, clamped.lensZoom)
            .putFloat(KEY_GLASS_REFRACTION_CURVE, clamped.refractionCurve)
            .putFloat(KEY_GLASS_DISPERSION, clamped.dispersion)
            .apply()
    }

    fun resetLiquidGlassOptics(context: Context): LiquidGlassOptics {
        val defaults = LiquidGlassOptics()
        setLiquidGlassOptics(context, defaults)
        return defaults
    }

    fun normalizeDistance(meters: Int): Int {
        return if (meters in SUPPORTED_DISTANCES) meters else DEFAULT_PRE_ALERT_METERS
    }
}
