package com.example.util.liquidglass

import android.content.Context
import android.os.Build

/**
 * Persistent LiquidGlass configuration matching the user's AppSettings specification.
 * All toggles default to false until enabled by the user.
 */
data class LiquidGlassConfigSnapshot(
    val liquidGlass: Boolean = false,
    val glassPerformance: Boolean = false,
    val progressiveBlur: Boolean = false,
    val reduceDynamicBlur: Boolean = false,
    val reduceAnimation: Boolean = false
) {
    val isLensEnabled: Boolean
        get() = liquidGlass && !glassPerformance && !reduceDynamicBlur && LiquidGlassSettings.supportsAgslShader()

    val isDynamicBlurEnabled: Boolean
        get() = liquidGlass && !reduceDynamicBlur && LiquidGlassSettings.supportsRenderEffect()

    val isProgressiveTopBlurEnabled: Boolean
        get() = liquidGlass && progressiveBlur && !reduceDynamicBlur && LiquidGlassSettings.supportsRenderEffect()
}

object LiquidGlassSettings {

    private const val PREFS_NAME = "pinwake_liquid_glass_prefs"
    private const val KEY_LIQUID_GLASS = "liquid_glass"
    private const val KEY_GLASS_PERFORMANCE = "glass_performance"
    private const val KEY_PROGRESSIVE_BLUR = "progressive_blur"
    private const val KEY_REDUCE_DYNAMIC_BLUR = "reduce_dynamic_blur"
    private const val KEY_REDUCE_ANIMATION = "reduce_animation"

    fun supportsRenderEffect(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    fun supportsAgslShader(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isLiquidGlassEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LIQUID_GLASS, false)

    fun setLiquidGlassEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_LIQUID_GLASS, enabled).apply()
    }

    fun isGlassPerformanceEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_GLASS_PERFORMANCE, false)

    fun setGlassPerformanceEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_GLASS_PERFORMANCE, enabled).apply()
    }

    fun isProgressiveBlurEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PROGRESSIVE_BLUR, false)

    fun setProgressiveBlurEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_PROGRESSIVE_BLUR, enabled).apply()
    }

    fun isReduceDynamicBlurEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_REDUCE_DYNAMIC_BLUR, false)

    fun setReduceDynamicBlurEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_REDUCE_DYNAMIC_BLUR, enabled).apply()
    }

    fun isReduceAnimationEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_REDUCE_ANIMATION, false)

    fun setReduceAnimationEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_REDUCE_ANIMATION, enabled).apply()
    }

    fun getSnapshot(context: Context): LiquidGlassConfigSnapshot {
        val sp = prefs(context)
        return LiquidGlassConfigSnapshot(
            liquidGlass = sp.getBoolean(KEY_LIQUID_GLASS, false),
            glassPerformance = sp.getBoolean(KEY_GLASS_PERFORMANCE, false),
            progressiveBlur = sp.getBoolean(KEY_PROGRESSIVE_BLUR, false),
            reduceDynamicBlur = sp.getBoolean(KEY_REDUCE_DYNAMIC_BLUR, false),
            reduceAnimation = sp.getBoolean(KEY_REDUCE_ANIMATION, false)
        )
    }

    fun resetDefaults(context: Context) {
        prefs(context).edit()
            .putBoolean(KEY_LIQUID_GLASS, false)
            .putBoolean(KEY_GLASS_PERFORMANCE, false)
            .putBoolean(KEY_PROGRESSIVE_BLUR, false)
            .putBoolean(KEY_REDUCE_DYNAMIC_BLUR, false)
            .putBoolean(KEY_REDUCE_ANIMATION, false)
            .apply()
    }
}
