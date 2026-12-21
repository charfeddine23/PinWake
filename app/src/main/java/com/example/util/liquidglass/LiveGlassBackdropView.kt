package com.example.util.liquidglass

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import com.example.R

/**
 * Dedicated hardware-accelerated backdrop layer that mirrors the bounds of a floating glass
 * overlay view, draws the clipped live pixels of a non-GL sibling [sourceView] underneath it,
 * and applies Android 12+ RenderEffect blur / Android 13+ AGSL chromatic lens refraction solely
 * to itself so foreground text and icons stay razor-sharp.
 */
@SuppressLint("ViewConstructor")
class LiveGlassBackdropView(
    context: Context,
    private val overlayView: View,
    private val sourceView: View,
    private var cornerRadiusDp: Float
) : View(context) {

    private val density = resources.displayMetrics.density
    private val overlayLoc = IntArray(2)
    private val sourceLoc = IntArray(2)
    private val parentLoc = IntArray(2)
    private var isCapturing = false
    private var currentConfig: LiquidGlassConfigSnapshot = LiquidGlassSettings.getSnapshot(context)

    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        if (visibility == View.VISIBLE && currentConfig.isDynamicBlurEnabled && overlayView.visibility == View.VISIBLE) {
            syncBoundsWithOverlay()
            invalidate()
        }
        true
    }

    private val layoutListener = OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        syncBoundsWithOverlay()
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setTag(R.id.tag_liquid_glass_backdrop, true)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                if (view.width <= 0 || view.height <= 0) return
                val maxR = minOf(view.width, view.height) * 0.5f
                val r = (cornerRadiusDp * density).coerceAtMost(maxR)
                outline.setRoundRect(0, 0, view.width, view.height, r)
            }
        }
    }

    fun updateConfig(config: LiquidGlassConfigSnapshot, radiusDp: Float) {
        currentConfig = config
        if (cornerRadiusDp != radiusDp) {
            cornerRadiusDp = radiusDp
            invalidateOutline()
        }
        if (!config.liquidGlass || !config.isDynamicBlurEnabled) {
            visibility = GONE
            LiquidGlassHelper.clearRenderEffect(this)
            setTag(R.id.tag_liquid_glass_update_fn, null)
            return
        }
        visibility = if (overlayView.visibility == VISIBLE) VISIBLE else GONE
        syncBoundsWithOverlay()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            LiquidGlassHelper.applyBackdropEffect(
                target = this,
                cornerRadiusDp = cornerRadiusDp,
                snapshot = config
            )
        }
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        overlayView.addOnLayoutChangeListener(layoutListener)
        sourceView.viewTreeObserver.addOnPreDrawListener(preDrawListener)
        syncBoundsWithOverlay()
        if (currentConfig.liquidGlass && currentConfig.isDynamicBlurEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            LiquidGlassHelper.applyBackdropEffect(
                target = this,
                cornerRadiusDp = cornerRadiusDp,
                snapshot = currentConfig
            )
        }
    }

    override fun onDetachedFromWindow() {
        overlayView.removeOnLayoutChangeListener(layoutListener)
        val vto = sourceView.viewTreeObserver
        if (vto.isAlive) {
            vto.removeOnPreDrawListener(preDrawListener)
        }
        super.onDetachedFromWindow()
    }

    fun syncBoundsWithOverlay() {
        val parentView = parent as? ViewGroup ?: return
        val w = overlayView.width
        val h = overlayView.height
        if (w <= 0 || h <= 0) return

        val lp = layoutParams
        if (lp != null && (lp.width != w || lp.height != h)) {
            lp.width = w
            lp.height = h
            layoutParams = lp
        }

        overlayView.getLocationInWindow(overlayLoc)
        parentView.getLocationInWindow(parentLoc)
        val targetX = (overlayLoc[0] - parentLoc[0]).toFloat()
        val targetY = (overlayLoc[1] - parentLoc[1]).toFloat()
        if (x != targetX) x = targetX
        if (y != targetY) y = targetY

        val targetElevation = (overlayView.elevation - 0.5f).coerceAtLeast(0f)
        if (elevation != targetElevation) elevation = targetElevation
        if (translationZ != overlayView.translationZ) translationZ = overlayView.translationZ
    }

    override fun onDraw(canvas: Canvas) {
        if (isCapturing || !currentConfig.liquidGlass || !currentConfig.isDynamicBlurEnabled) return
        if (width <= 0 || height <= 0 || sourceView.width <= 0 || sourceView.height <= 0) return

        isCapturing = true
        try {
            sourceView.getLocationInWindow(sourceLoc)
            overlayView.getLocationInWindow(overlayLoc)
            val dx = (sourceLoc[0] - overlayLoc[0]).toFloat()
            val dy = (sourceLoc[1] - overlayLoc[1]).toFloat()

            val saveCount = canvas.save()
            canvas.translate(dx, dy)
            sourceView.draw(canvas)
            canvas.restoreToCount(saveCount)
        } catch (_: Throwable) {
            // Gracefully skip a frame if source view cannot be rendered into this canvas
        } finally {
            isCapturing = false
        }
    }
}
