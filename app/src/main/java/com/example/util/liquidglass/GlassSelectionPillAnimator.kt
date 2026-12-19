package com.example.util.liquidglass

import android.animation.ValueAnimator
import android.os.Build
import android.view.View
import android.view.animation.OvershootInterpolator
import kotlin.math.abs

/**
 * Animates the floating LiquidGlass selection pill using the exact spring feel,
 * squash & stretch deformation limits (+/-12%), and PILL_GROW_HEIGHT (9dp) from spec.
 * Honors [LiquidGlassConfigSnapshot.reduceAnimation] by snapping instantly.
 */
object GlassSelectionPillAnimator {

    fun animatePillTransition(
        pillView: View,
        targetScaleX: Float = 1.0f,
        targetScaleY: Float = 1.0f,
        isPressed: Boolean = false
    ) {
        val snapshot = LiquidGlassSettings.getSnapshot(pillView.context)
        val density = pillView.resources.displayMetrics.density
        val growRatio = if (isPressed) {
            val baseH = pillView.height.takeIf { it > 0 }?.toFloat() ?: (32f * density)
            val growPx = LiquidGlassSpec.PILL_GROW_HEIGHT_DP * density
            ((baseH + growPx) / baseH).coerceIn(1.0f, 1f + LiquidGlassSpec.MAX_DEFORMATION)
        } else {
            1.0f
        }

        val finalX = (targetScaleX * if (isPressed) 1f + LiquidGlassSpec.STRETCH * 0.5f else 1f)
            .coerceIn(1f - LiquidGlassSpec.MAX_DEFORMATION, 1f + LiquidGlassSpec.MAX_DEFORMATION)
        val finalY = (targetScaleY * growRatio)
            .coerceIn(1f - LiquidGlassSpec.MAX_DEFORMATION, 1f + LiquidGlassSpec.MAX_DEFORMATION)

        if (snapshot.reduceAnimation) {
            pillView.animate().cancel()
            pillView.scaleX = finalX
            pillView.scaleY = finalY
            return
        }

        val durationMs = (LiquidGlassSpec.RESPONSE_TIME_S * 1000f).toLong().coerceAtLeast(120L)
        pillView.animate()
            .scaleX(finalX)
            .scaleY(finalY)
            .setDuration(durationMs)
            .setInterpolator(OvershootInterpolator(1f + (1f - LiquidGlassSpec.GLASS_SPRING_DAMPING_RATIO)))
            .start()
    }

    /**
     * Plays a squash-and-stretch spring pulse when switching tabs on the floating bottom bar.
     */
    fun pulseSelection(pillView: View, isDark: Boolean) {
        val snapshot = LiquidGlassSettings.getSnapshot(pillView.context)
        if (!snapshot.liquidGlass) return
        val density = pillView.resources.displayMetrics.density

        LiquidGlassHelper.applySurface(
            view = pillView,
            isDark = isDark,
            cornerRadiusDp = 999f,
            shadowSpec = LiquidGlassSpec.ShadowSpec.Pill,
            isIndicatorPill = true
        )

        if (snapshot.reduceAnimation) {
            pillView.scaleX = 1f
            pillView.scaleY = 1f
            return
        }

        val stretchX = (1f + LiquidGlassSpec.MAX_DEFORMATION * LiquidGlassSpec.STRETCH * 4f)
            .coerceAtMost(1f + LiquidGlassSpec.MAX_DEFORMATION)
        val squashY = (1f - LiquidGlassSpec.MAX_DEFORMATION * LiquidGlassSpec.SQUASH)
            .coerceAtLeast(1f - LiquidGlassSpec.MAX_DEFORMATION)

        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = (LiquidGlassSpec.SAMPLE_WINDOW_S * 1000f).toLong()
            interpolator = OvershootInterpolator(1.35f)
            addUpdateListener { anim ->
                val p = anim.animatedValue as Float
                val inv = 1f - p
                val wave = inv * abs(kotlin.math.sin(p * Math.PI * 1.5).toFloat())
                pillView.scaleX = 1f + (stretchX - 1f) * wave
                pillView.scaleY = 1f - (1f - squashY) * wave
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    val liftPx = LiquidGlassSpec.PILL_GROW_HEIGHT_DP * density * 0.45f * wave
                    pillView.translationY = -liftPx
                }
            }
            start()
        }
    }
}
