package com.example.util.liquidglass

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import com.example.R

/**
 * Applies LiquidGlass surfaces, RenderEffect/AGSL blur chains, shadow geometry, and
 * progressive top fade blur overlays to Android Views while respecting all 5 settings flags.
 */
object LiquidGlassHelper {

    fun applySurface(
        view: View,
        isDark: Boolean,
        cornerRadiusDp: Float,
        shadowSpec: LiquidGlassSpec.ShadowSpec = LiquidGlassSpec.ShadowSpec.Default,
        isIndicatorPill: Boolean = false
    ) {
        val snapshot = LiquidGlassSettings.getSnapshot(view.context)
        if (!snapshot.liquidGlass) return

        val density = view.resources.displayMetrics.density
        saveOriginalShadowStateIfNeeded(view)
        val drawable = LiquidGlassDrawable(
            density = density,
            isDark = isDark,
            cornerRadiusDp = cornerRadiusDp,
            highlightSpec = LiquidGlassSpec.HighlightSpec.Default,
            shadowSpec = shadowSpec,
            isIndicatorPill = isIndicatorPill
        )
        view.background = drawable
        view.elevation = shadowSpec.radiusDp * density * 0.5f

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            view.outlineAmbientShadowColor = shadowSpec.color
            view.outlineSpotShadowColor = shadowSpec.color
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            applyDynamicEffect(
                target = view,
                cornerRadiusDp = cornerRadiusDp,
                snapshot = snapshot,
                overrideLensHeightDp = if (isIndicatorPill) LiquidGlassSpec.PILL_LENS_HEIGHT_DP else null,
                overrideLensAmountDp = if (isIndicatorPill) LiquidGlassSpec.PILL_LENS_AMOUNT_DP else null,
                overrideChromaticAberration = if (isIndicatorPill) LiquidGlassSpec.PILL_CHROMATIC_ABERRATION else null
            )
        }
    }

    private fun saveOriginalShadowStateIfNeeded(view: View) {
        if (view.getTag(R.id.tag_liquid_glass_orig_elevation) == null) {
            view.setTag(R.id.tag_liquid_glass_orig_elevation, view.elevation)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (view.getTag(R.id.tag_liquid_glass_orig_ambient) == null) {
                view.setTag(R.id.tag_liquid_glass_orig_ambient, view.outlineAmbientShadowColor)
            }
            if (view.getTag(R.id.tag_liquid_glass_orig_spot) == null) {
                view.setTag(R.id.tag_liquid_glass_orig_spot, view.outlineSpotShadowColor)
            }
        }
    }

    /**
     * Restores original elevation, outline shadow colors, clears RenderEffect, and hides any
     * attached live backdrop view when LiquidGlass is turned off or a pill becomes unselected.
     */
    fun resetSurface(view: View, fallbackBackgroundRes: Int? = null) {
        if (fallbackBackgroundRes != null) {
            view.setBackgroundResource(fallbackBackgroundRes)
        }
        val origElev = view.getTag(R.id.tag_liquid_glass_orig_elevation) as? Float
        if (origElev != null) {
            view.elevation = origElev
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val origAmbient = view.getTag(R.id.tag_liquid_glass_orig_ambient) as? Int
            val origSpot = view.getTag(R.id.tag_liquid_glass_orig_spot) as? Int
            if (origAmbient != null) view.outlineAmbientShadowColor = origAmbient
            if (origSpot != null) view.outlineSpotShadowColor = origSpot
        }
        clearRenderEffect(view)
        detachLiveBackdrop(view)
    }

    /**
     * Attaches or updates a [LiveGlassBackdropView] behind [overlayView] inside [parent] to render
     * genuine live RenderEffect blur / AGSL refraction of [sourceView] without blurring foreground
     * text or icons.
     */
    fun attachOrUpdateLiveBackdrop(
        parent: ViewGroup,
        overlayView: View,
        sourceView: View,
        cornerRadiusDp: Float
    ) {
        val snapshot = LiquidGlassSettings.getSnapshot(parent.context)
        val existing = overlayView.getTag(R.id.tag_liquid_glass_backdrop_view) as? LiveGlassBackdropView
        if (!snapshot.liquidGlass || !snapshot.isDynamicBlurEnabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            existing?.updateConfig(snapshot, cornerRadiusDp)
            return
        }
        val backdrop = existing ?: LiveGlassBackdropView(
            context = parent.context,
            overlayView = overlayView,
            sourceView = sourceView,
            cornerRadiusDp = cornerRadiusDp
        ).also { created ->
            val idx = parent.indexOfChild(overlayView).coerceAtLeast(0)
            val lp = ViewGroup.LayoutParams(
                overlayView.width.coerceAtLeast(1),
                overlayView.height.coerceAtLeast(1)
            )
            parent.addView(created, idx, lp)
            overlayView.setTag(R.id.tag_liquid_glass_backdrop_view, created)
        }
        backdrop.updateConfig(snapshot, cornerRadiusDp)
    }

    fun detachLiveBackdrop(overlayView: View) {
        val existing = overlayView.getTag(R.id.tag_liquid_glass_backdrop_view) as? LiveGlassBackdropView ?: return
        existing.visibility = View.GONE
        clearRenderEffect(existing)
    }

    fun clearRenderEffect(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { view.setRenderEffect(null) }
        }
    }

    /**
     * Applies the live AGSL lens / RenderEffect blur chain directly to a dedicated backdrop view
     * (never blurring sibling text/icons). Automatically updates on bounds changes.
     */
    fun applyBackdropEffect(
        target: View,
        cornerRadiusDp: Float,
        snapshot: LiquidGlassConfigSnapshot,
        overrideLensHeightDp: Float? = null,
        overrideLensAmountDp: Float? = null,
        overrideChromaticAberration: Boolean? = null
    ) {
        target.setTag(R.id.tag_liquid_glass_backdrop, true)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (!snapshot.isDynamicBlurEnabled) {
            runCatching { target.setRenderEffect(null) }
            target.setTag(R.id.tag_liquid_glass_update_fn, null)
            return
        }
        applyDynamicEffect(
            target = target,
            cornerRadiusDp = cornerRadiusDp,
            snapshot = snapshot,
            overrideLensHeightDp = overrideLensHeightDp,
            overrideLensAmountDp = overrideLensAmountDp,
            overrideChromaticAberration = overrideChromaticAberration
        )
    }

    private fun applyDynamicEffect(
        target: View,
        cornerRadiusDp: Float,
        snapshot: LiquidGlassConfigSnapshot,
        overrideLensHeightDp: Float? = null,
        overrideLensAmountDp: Float? = null,
        overrideChromaticAberration: Boolean? = null
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (!snapshot.isDynamicBlurEnabled) {
            runCatching { target.setRenderEffect(null) }
            return
        }
        val density = target.resources.displayMetrics.density
        fun updateEffect() {
            // Note: View.setRenderEffect blurs the view's own content. For container surfaces
            // that contain crisp text/icons we only apply AGSL lens/blur to dedicated glass
            // backdrop layers tagged with R.id.tag_liquid_glass_backdrop.
            val isBackdrop = target.getTag(R.id.tag_liquid_glass_backdrop) == true
            if (!isBackdrop) return
            val w = target.width.toFloat()
            val h = target.height.toFloat()
            val effect = LiquidGlassShaders.createSurfaceRenderEffect(
                widthPx = w,
                heightPx = h,
                cornerRadiusPx = cornerRadiusDp * density,
                density = density,
                snapshot = snapshot,
                overrideLensHeightDp = overrideLensHeightDp,
                overrideLensAmountDp = overrideLensAmountDp,
                overrideChromaticAberration = overrideChromaticAberration
            )
            runCatching { target.setRenderEffect(effect) }
        }
        target.setTag(R.id.tag_liquid_glass_update_fn, { updateEffect() })
        updateEffect()
        if (target.getTag(R.id.tag_liquid_glass_layout_listener) == null) {
            val listener = View.OnLayoutChangeListener { v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                if ((right - left) != (oldRight - oldLeft) || (bottom - top) != (oldBottom - oldTop)) {
                    @Suppress("UNCHECKED_CAST")
                    (v.getTag(R.id.tag_liquid_glass_update_fn) as? () -> Unit)?.invoke()
                }
            }
            target.setTag(R.id.tag_liquid_glass_layout_listener, listener)
            target.addOnLayoutChangeListener(listener)
        }
    }

    /**
     * Attaches a progressive TopFadeBlur scrim behind a top header bar using the exact
     * 8 EaseInOut stops starting at [LiquidGlassSpec.FOOT_FADE_START] (0.60), BLUR_MAX = 24dp,
     * FADE_RUN = 16dp, TopBarContentHeight = 52dp, TopBarContentGap = 12dp.
     */
    fun attachOrUpdateTopFadeBlur(
        container: ViewGroup,
        topBarView: View,
        sysTopInsetPx: Int,
        isDark: Boolean
    ) {
        val snapshot = LiquidGlassSettings.getSnapshot(container.context)
        val existing = container.findViewWithTag<View>(TOP_FADE_TAG)
        if (!snapshot.liquidGlass || !snapshot.progressiveBlur) {
            existing?.visibility = View.GONE
            return
        }

        val density = container.resources.displayMetrics.density
        val totalHeight = sysTopInsetPx +
            ((LiquidGlassSpec.TOP_BAR_CONTENT_HEIGHT_DP +
                LiquidGlassSpec.TOP_BAR_CONTENT_GAP_DP +
                LiquidGlassSpec.TOP_FADE_RUN_DP) * density).toInt()

        val fadeView = existing ?: View(container.context).apply {
            tag = TOP_FADE_TAG
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setTag(R.id.tag_liquid_glass_backdrop, true)
            val lp = if (container is CoordinatorLayout) {
                CoordinatorLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    totalHeight
                ).apply { gravity = Gravity.TOP }
            } else {
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    totalHeight,
                    Gravity.TOP
                )
            }
            val barIdx = container.indexOfChild(topBarView).coerceAtLeast(0)
            container.addView(this, barIdx, lp)
        }

        if (fadeView.visibility != View.VISIBLE) {
            fadeView.visibility = View.VISIBLE
        }
        val existingLp = fadeView.layoutParams as? ViewGroup.MarginLayoutParams
        if (existingLp != null) {
            if (existingLp.height != totalHeight) {
                existingLp.height = totalHeight
                fadeView.layoutParams = existingLp
            }
        } else {
            fadeView.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                totalHeight,
                Gravity.TOP
            )
        }

        val baseRgb = if (isDark) LiquidGlassSpec.DARK_SURFACE_RGB else LiquidGlassSpec.LIGHT_SURFACE_RGB
        val stops = LiquidGlassSpec.topFadeStops()
        val colors = stops.map { (_, alphaWeight) ->
            val a = (alphaWeight * LiquidGlassSpec.SURFACE_OPACITY * 255f).toInt().coerceIn(0, 255)
            Color.argb(a, (baseRgb shr 16) and 0xFF, (baseRgb shr 8) and 0xFF, baseRgb and 0xFF)
        }.toIntArray()

        val grad = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                Color.argb((LiquidGlassSpec.SURFACE_OPACITY * 255f).toInt(), (baseRgb shr 16) and 0xFF, (baseRgb shr 8) and 0xFF, baseRgb and 0xFF)
            ) + colors
        )
        fadeView.background = grad

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && snapshot.isProgressiveTopBlurEnabled) {
            fun applyFade() {
                if (fadeView.width <= 0 || fadeView.height <= 0) return
                val effect = LiquidGlassShaders.createTopFadeRenderEffect(
                    widthPx = fadeView.width.toFloat(),
                    heightPx = fadeView.height.toFloat(),
                    density = density
                )
                runCatching { fadeView.setRenderEffect(effect) }
            }
            fadeView.setTag(R.id.tag_liquid_glass_update_fn, { applyFade() })
            if (fadeView.getTag(R.id.tag_liquid_glass_layout_listener) == null) {
                val listener = View.OnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
                    if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                        @Suppress("UNCHECKED_CAST")
                        (v.getTag(R.id.tag_liquid_glass_update_fn) as? () -> Unit)?.invoke()
                    }
                }
                fadeView.setTag(R.id.tag_liquid_glass_layout_listener, listener)
                fadeView.addOnLayoutChangeListener(listener)
            }
            if (fadeView.width > 0 && fadeView.height > 0) {
                applyFade()
            } else {
                fadeView.post { applyFade() }
            }
        } else {
            fadeView.setTag(R.id.tag_liquid_glass_update_fn, null)
            clearRenderEffect(fadeView)
        }
        ViewCompat.setTranslationZ(fadeView, 0f)
    }

    /**
     * Generates a human-readable capability summary for the Settings screen.
     */
    fun capabilitySummary(isArabic: Boolean): String {
        return when {
            LiquidGlassSettings.supportsAgslShader() -> if (isArabic) {
                "Android 13+: عدسة انكسار كاملة + تشويش RenderEffect + تشتت لوني"
            } else {
                "Android 13+: Full AGSL lens refraction + RenderEffect blur + chromatic dispersion"
            }
            LiquidGlassSettings.supportsRenderEffect() -> if (isArabic) {
                "Android 12: ضبابية RenderEffect + تشبع لوني (بدون عدسة انكسار)"
            } else {
                "Android 12: RenderEffect blur + vibrancy (no AGSL lens refraction)"
            }
            else -> if (isArabic) {
                "وضع الأسطح الزجاجية المتوافق (يتطلب Android 12+ للضبابية الحية)"
            } else {
                "Classic translucent glass fallback (Android 12+ required for live blur)"
            }
        }
    }

    private const val TOP_FADE_TAG = "liquid_glass_top_fade_overlay"
}
