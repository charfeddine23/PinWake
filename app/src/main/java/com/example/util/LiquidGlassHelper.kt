package com.example.util

import android.graphics.Color
import android.os.Build
import android.view.ViewOutlineProvider
import androidx.annotation.DrawableRes
import com.example.R
import eightbitlab.com.blurview.BlurTarget
import eightbitlab.com.blurview.BlurView

const val LIQUID_GLASS_BLUR_RADIUS = 24f

/**
 * Configures Apple-style real-time backdrop Liquid Glass on any [BlurView].
 *
 * - API 31+ with Liquid Glass enabled: RenderEffect backdrop blur (radius 24f) through [blurTarget],
 *   translucent white tint & 1dp specular stroke via [glassBackgroundRes], clipped to outline.
 * - API < 31 or when disabled in Settings: disables backdrop blur and applies solid/opaque fallback
 *   ([fallbackBackgroundRes], `#CC1C1C1E` in dark mode or daylight porcelain in light mode).
 */
fun BlurView.setupLiquidGlass(
    blurTarget: BlurTarget,
    @DrawableRes glassBackgroundRes: Int = R.drawable.glass_pill,
    @DrawableRes fallbackBackgroundRes: Int = R.drawable.glass_pill_fallback,
    blurRadius: Float = LIQUID_GLASS_BLUR_RADIUS,
    enabled: Boolean = PreAlertPreferences.isLiquidGlassEnabled(context),
    overlayColor: Int = Color.TRANSPARENT
): BlurView {
    outlineProvider = ViewOutlineProvider.BACKGROUND
    clipToOutline = true

    val supportsRealtimeBlur = enabled &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        !"robolectric".equals(Build.FINGERPRINT, ignoreCase = true)

    if (supportsRealtimeBlur) {
        setBackgroundResource(glassBackgroundRes)
        setupWith(blurTarget)
            .setOverlayColor(overlayColor)
            .setBlurRadius(blurRadius)
            .setBlurAutoUpdate(true)
            .setBlurEnabled(true)
    } else {
        setBackgroundResource(fallbackBackgroundRes)
        if (!"robolectric".equals(Build.FINGERPRINT, ignoreCase = true)) {
            setBlurEnabled(false)
        }
    }
    invalidate()
    return this
}

fun BlurView.updateLiquidGlassState(
    @DrawableRes glassBackgroundRes: Int = R.drawable.glass_pill,
    @DrawableRes fallbackBackgroundRes: Int = R.drawable.glass_pill_fallback,
    overlayColor: Int = Color.TRANSPARENT,
    enabled: Boolean = PreAlertPreferences.isLiquidGlassEnabled(context)
) {
    val supportsRealtimeBlur = enabled &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        !"robolectric".equals(Build.FINGERPRINT, ignoreCase = true)

    if (supportsRealtimeBlur) {
        setBackgroundResource(glassBackgroundRes)
        setOverlayColor(overlayColor)
    } else {
        setBackgroundResource(fallbackBackgroundRes)
    }
}
