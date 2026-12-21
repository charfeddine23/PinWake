package com.example.util.liquidglass

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.OvershootInterpolator
import java.util.WeakHashMap
import kotlin.math.abs

/**
 * Animates the floating LiquidGlass selection pill using the exact spring feel,
 * squash & stretch deformation limits (+/-12%), and PILL_GROW_HEIGHT (9dp) from spec.
 * Honors [LiquidGlassConfigSnapshot.reduceAnimation] by snapping instantly.
 */
object GlassSelectionPillAnimator {

    private val activePulseAnimators = WeakHashMap<View, ValueAnimator>()

    fun cancelAndReset(pillView: View) {
        activePulseAnimators.remove(pillView)?.cancel()
        pillView.animate().cancel()
        pillView.scaleX = 1f
        pillView.scaleY = 1f
        pillView.translationY = 0f
    }

    fun animatePillTransition(
        pillView: View,
        targetScaleX: Float = 1.0f,
        targetScaleY: Float = 1.0f,
        isPressed: Boolean = false
    ) {
        activePulseAnimators.remove(pillView)?.cancel()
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
            pillView.translationY = 0f
            return
        }

        val durationMs = (LiquidGlassSpec.RESPONSE_TIME_S * 1000f).toLong().coerceAtLeast(120L)
        pillView.animate()
            .scaleX(finalX)
            .scaleY(finalY)
            .translationY(0f)
            .setDuration(durationMs)
            .setInterpolator(OvershootInterpolator(1f + (1f - LiquidGlassSpec.GLASS_SPRING_DAMPING_RATIO)))
            .start()
    }

    /**
     * Plays a squash-and-stretch spring pulse on the glass pill (and optional synced backdrop copy).
     * Never overwrites the pill's background surface unless [applyIndicatorSurface] is true.
     */
    fun pulseSelection(
        pillView: View,
        isDark: Boolean,
        backdropView: View? = null,
        applyIndicatorSurface: Boolean = false
    ) {
        activePulseAnimators.remove(pillView)?.cancel()
        pillView.animate().cancel()
        backdropView?.let {
            activePulseAnimators.remove(it)?.cancel()
            it.animate().cancel()
        }

        val snapshot = LiquidGlassSettings.getSnapshot(pillView.context)
        if (!snapshot.liquidGlass) {
            pillView.scaleX = 1f
            pillView.scaleY = 1f
            pillView.translationY = 0f
            backdropView?.scaleX = 1f
            backdropView?.scaleY = 1f
            backdropView?.translationY = 0f
            return
        }

        if (applyIndicatorSurface) {
            LiquidGlassHelper.applySurface(
                view = pillView,
                isDark = isDark,
                cornerRadiusDp = 999f,
                shadowSpec = LiquidGlassSpec.ShadowSpec.Pill,
                isIndicatorPill = true
            )
        }

        if (snapshot.reduceAnimation) {
            pillView.scaleX = 1f
            pillView.scaleY = 1f
            pillView.translationY = 0f
            backdropView?.scaleX = 1f
            backdropView?.scaleY = 1f
            backdropView?.translationY = 0f
            return
        }

        val density = pillView.resources.displayMetrics.density
        val stretchX = (1f + LiquidGlassSpec.MAX_DEFORMATION * LiquidGlassSpec.STRETCH * 4f)
            .coerceAtMost(1f + LiquidGlassSpec.MAX_DEFORMATION)
        val squashY = (1f - LiquidGlassSpec.MAX_DEFORMATION * LiquidGlassSpec.SQUASH)
            .coerceAtLeast(1f - LiquidGlassSpec.MAX_DEFORMATION)

        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = (LiquidGlassSpec.SAMPLE_WINDOW_S * 1000f).toLong()
            interpolator = OvershootInterpolator(1.35f)
            addUpdateListener { anim ->
                val p = anim.animatedValue as Float
                val inv = 1f - p
                val wave = inv * abs(kotlin.math.sin(p * Math.PI * 1.5).toFloat())
                val sx = 1f + (stretchX - 1f) * wave
                val sy = 1f - (1f - squashY) * wave
                val liftPx = -(LiquidGlassSpec.PILL_GROW_HEIGHT_DP * density * 0.45f * wave)

                pillView.scaleX = sx
                pillView.scaleY = sy
                pillView.translationY = liftPx

                backdropView?.scaleX = sx
                backdropView?.scaleY = sy
                backdropView?.translationY = liftPx
            }
            addListener(object : AnimatorListenerAdapter() {
                private fun reset() {
                    activePulseAnimators.remove(pillView)
                    backdropView?.let { activePulseAnimators.remove(it) }
                    pillView.scaleX = 1f
                    pillView.scaleY = 1f
                    pillView.translationY = 0f
                    backdropView?.scaleX = 1f
                    backdropView?.scaleY = 1f
                    backdropView?.translationY = 0f
                }

                override fun onAnimationEnd(animation: Animator) = reset()
                override fun onAnimationCancel(animation: Animator) = reset()
            })
        }
        activePulseAnimators[pillView] = animator
        backdropView?.let { activePulseAnimators[it] = animator }
        animator.start()
    }
}
