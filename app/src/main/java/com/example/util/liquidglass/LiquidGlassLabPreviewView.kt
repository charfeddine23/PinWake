package com.example.util.liquidglass

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.example.R
import kotlin.math.abs

/**
 * Interactive LiquidGlass live lab preview window.
 * Renders a vibrant mini-map geometric scene with a real, clipped backdrop copy underneath a
 * translucent glass pill so Android 12+ RenderEffect blur/vibrancy and Android 13+ AGSL
 * 7-sample chromatic refraction lens visibly react in real time to every toggle and drag.
 */
class LiquidGlassLabPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private var config: LiquidGlassConfigSnapshot = LiquidGlassConfigSnapshot()
    private var isDarkMode: Boolean = false

    // Normalized pill horizontal center (0.0 = left limit, 1.0 = right limit)
    private var pillBias: Float = 0.5f
    private var lastTouchX: Float = 0f
    private var isDragging: Boolean = false

    private val baseSceneView: SceneCanvasView
    private val topFadeBackdropView: SceneCanvasView
    private val topFadeTintView: View
    private val pillBackdropView: SceneCanvasView
    private val pillSurfaceOverlay: FrameLayout
    private val pillIconView: ImageView
    private val pillLabelView: TextView

    private val topBarHeightPx = (40f * density).toInt()
    private val pillWidthPx = (180f * density).toInt()
    private val pillHeightPx = (52f * density).toInt()

    init {
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, 18f * density)
            }
        }

        // 1. Base crisp colorful map-inspired scene
        baseSceneView = SceneCanvasView(context).apply {
            isClickable = false
            isFocusable = false
        }
        addView(baseSceneView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 2. Top Fade Blur preview layer (clips top strip of identical scene + progressive blur mask)
        topFadeBackdropView = SceneCanvasView(context).apply {
            isClickable = false
            isFocusable = false
            setTag(R.id.tag_liquid_glass_backdrop, true)
            visibility = View.GONE
        }
        addView(topFadeBackdropView, LayoutParams(LayoutParams.MATCH_PARENT, topBarHeightPx))

        topFadeTintView = View(context).apply {
            isClickable = false
            isFocusable = false
            visibility = View.GONE
        }
        addView(topFadeTintView, LayoutParams(LayoutParams.MATCH_PARENT, topBarHeightPx))

        // 3. Real clipped glass pill backdrop (same scene offset negatively so lens aligns pixel-for-pixel)
        pillBackdropView = SceneCanvasView(context).apply {
            isClickable = false
            isFocusable = false
            setTag(R.id.tag_liquid_glass_backdrop, true)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val r = minOf(view.width, view.height) * 0.5f
                    outline.setRoundRect(0, 0, view.width, view.height, r)
                }
            }
        }
        addView(pillBackdropView, LayoutParams(pillWidthPx, pillHeightPx))

        // 4. Specular highlight, edge stroke, and crisp icon/label overlay floating above refracted copy
        pillIconView = ImageView(context).apply {
            setImageResource(R.drawable.ic_pin_wake)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        pillLabelView = TextView(context).apply {
            text = context.getString(R.string.settings_liquid_glass_enable_title)
            textSize = 13f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
        }
        val pillContent = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            val iconSize = (18f * density).toInt()
            addView(pillIconView, LinearLayout.LayoutParams(iconSize, iconSize))
            addView(
                pillLabelView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = (7f * density).toInt() }
            )
        }
        pillSurfaceOverlay = FrameLayout(context).apply {
            isClickable = false
            isFocusable = false
            elevation = 6f * density
            addView(
                pillContent,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            )
        }
        addView(pillSurfaceOverlay, LayoutParams(pillWidthPx, pillHeightPx))

        isClickable = true
        isFocusable = true
        refresh(LiquidGlassSettings.getSnapshot(context), isDarkMode)
    }

    fun refresh(snapshot: LiquidGlassConfigSnapshot, isDark: Boolean) {
        config = snapshot
        isDarkMode = isDark
        baseSceneView.isDark = isDark
        baseSceneView.invalidate()

        topFadeBackdropView.isDark = isDark
        topFadeBackdropView.invalidate()

        pillBackdropView.isDark = isDark
        pillBackdropView.invalidate()

        if (!config.liquidGlass || config.reduceAnimation) {
            GlassSelectionPillAnimator.cancelAndReset(pillSurfaceOverlay)
            GlassSelectionPillAnimator.cancelAndReset(pillBackdropView)
        }
        applyPillAppearance()
        applyTopFadeAppearance()
        repositionPill()
    }

    override fun onDetachedFromWindow() {
        GlassSelectionPillAnimator.cancelAndReset(pillSurfaceOverlay)
        GlassSelectionPillAnimator.cancelAndReset(pillBackdropView)
        super.onDetachedFromWindow()
    }

    private fun applyPillAppearance() {
        val drawable = if (config.liquidGlass) {
            LiquidGlassDrawable(
                density = density,
                isDark = isDarkMode,
                cornerRadiusDp = 999f,
                highlightSpec = LiquidGlassSpec.HighlightSpec.Default,
                shadowSpec = LiquidGlassSpec.ShadowSpec.Pill,
                isIndicatorPill = false
            )
        } else {
            null
        }

        val inkColor = LiquidGlassSpec.contentColor(isDarkMode)
        pillLabelView.setTextColor(inkColor)
        pillIconView.imageTintList = android.content.res.ColorStateList.valueOf(inkColor)

        if (config.liquidGlass) {
            pillSurfaceOverlay.background = drawable
            pillBackdropView.visibility = View.VISIBLE
            LiquidGlassHelper.applyBackdropEffect(
                target = pillBackdropView,
                cornerRadiusDp = 999f,
                snapshot = config,
                overrideLensHeightDp = LiquidGlassSpec.PILL_LENS_HEIGHT_DP,
                overrideLensAmountDp = LiquidGlassSpec.PILL_LENS_AMOUNT_DP,
                overrideChromaticAberration = LiquidGlassSpec.PILL_CHROMATIC_ABERRATION
            )
        } else {
            pillSurfaceOverlay.setBackgroundResource(R.drawable.glass_pill_fallback)
            pillBackdropView.visibility = View.GONE
            LiquidGlassHelper.clearRenderEffect(pillBackdropView)
        }
    }

    private fun applyTopFadeAppearance() {
        val showFade = config.liquidGlass && config.progressiveBlur
        topFadeBackdropView.visibility = if (showFade) View.VISIBLE else View.GONE
        topFadeTintView.visibility = if (showFade) View.VISIBLE else View.GONE
        if (!showFade) {
            LiquidGlassHelper.clearRenderEffect(topFadeBackdropView)
            return
        }

        val baseRgb = if (isDarkMode) LiquidGlassSpec.DARK_SURFACE_RGB else LiquidGlassSpec.LIGHT_SURFACE_RGB
        val stops = LiquidGlassSpec.topFadeStops()
        val colors = stops.map { (_, alphaWeight) ->
            val a = (alphaWeight * LiquidGlassSpec.SURFACE_OPACITY * 255f).toInt().coerceIn(0, 255)
            Color.argb(a, (baseRgb shr 16) and 0xFF, (baseRgb shr 8) and 0xFF, baseRgb and 0xFF)
        }.toIntArray()
        topFadeTintView.background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                Color.argb((LiquidGlassSpec.SURFACE_OPACITY * 255f).toInt(), (baseRgb shr 16) and 0xFF, (baseRgb shr 8) and 0xFF, baseRgb and 0xFF)
            ) + colors
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && config.isProgressiveTopBlurEnabled) {
            val applyEffect = {
                if (topFadeBackdropView.width > 0 && topFadeBackdropView.height > 0) {
                    val effect = LiquidGlassShaders.createTopFadeRenderEffect(
                        widthPx = topFadeBackdropView.width.toFloat(),
                        heightPx = topFadeBackdropView.height.toFloat(),
                        density = density
                    )
                    runCatching { topFadeBackdropView.setRenderEffect(effect) }
                }
            }
            if (topFadeBackdropView.width > 0) applyEffect() else topFadeBackdropView.post { applyEffect() }
        } else {
            LiquidGlassHelper.clearRenderEffect(topFadeBackdropView)
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        repositionPill()
        if (config.liquidGlass && config.isDynamicBlurEnabled) {
            LiquidGlassHelper.applyBackdropEffect(
                target = pillBackdropView,
                cornerRadiusDp = 999f,
                snapshot = config,
                overrideLensHeightDp = LiquidGlassSpec.PILL_LENS_HEIGHT_DP,
                overrideLensAmountDp = LiquidGlassSpec.PILL_LENS_AMOUNT_DP,
                overrideChromaticAberration = LiquidGlassSpec.PILL_CHROMATIC_ABERRATION
            )
        }
        if (config.liquidGlass && config.isProgressiveTopBlurEnabled) {
            applyTopFadeAppearance()
        }
    }

    private fun repositionPill() {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return

        val pad = 16f * density
        val minX = pad
        val maxX = (w - pillWidthPx - pad).coerceAtLeast(minX)
        val x = minX + (maxX - minX) * pillBias.coerceIn(0f, 1f)
        val y = ((h - pillHeightPx) * 0.50f).coerceAtLeast(10f * density)

        pillBackdropView.x = x
        pillBackdropView.y = y
        pillBackdropView.setSceneOffset(-x, -y, w.toFloat(), h.toFloat())

        pillSurfaceOverlay.x = x
        pillSurfaceOverlay.y = y
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = width.toFloat()
        if (w <= 0f) return super.onTouchEvent(event)
        val pad = 16f * density
        val span = (w - pillWidthPx - pad * 2f).coerceAtLeast(1f)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lastTouchX = event.x
                isDragging = false
                if (config.liquidGlass) {
                    GlassSelectionPillAnimator.animatePillTransition(
                        pillView = pillSurfaceOverlay,
                        isPressed = true
                    )
                    GlassSelectionPillAnimator.animatePillTransition(
                        pillView = pillBackdropView,
                        isPressed = true
                    )
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastTouchX
                if (abs(dx) > 2f * density) isDragging = true
                lastTouchX = event.x
                pillBias = (pillBias + dx / span).coerceIn(0f, 1f)
                repositionPill()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!isDragging && event.actionMasked == MotionEvent.ACTION_UP) {
                    // Tap cycles pill position and plays spring pulse on both overlay and refracted backdrop
                    pillBias = when {
                        pillBias < 0.35f -> 0.5f
                        pillBias < 0.70f -> 0.92f
                        else -> 0.08f
                    }
                    repositionPill()
                    if (config.liquidGlass) {
                        GlassSelectionPillAnimator.pulseSelection(
                            pillView = pillSurfaceOverlay,
                            isDark = isDarkMode,
                            backdropView = pillBackdropView,
                            applyIndicatorSurface = false
                        )
                    } else {
                        GlassSelectionPillAnimator.cancelAndReset(pillSurfaceOverlay)
                        GlassSelectionPillAnimator.cancelAndReset(pillBackdropView)
                    }
                } else {
                    GlassSelectionPillAnimator.animatePillTransition(
                        pillView = pillSurfaceOverlay,
                        isPressed = false
                    )
                    GlassSelectionPillAnimator.animatePillTransition(
                        pillView = pillBackdropView,
                        isPressed = false
                    )
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    /**
     * Vibrant mini-map vector scene with bright orbs, roads, and route line so blur/lens refraction
     * and chromatic dispersion are immediately visible.
     */
    private class SceneCanvasView(context: Context) : View(context) {
        var isDark: Boolean = false
        private var offsetX = 0f
        private var offsetY = 0f
        private var fullWidth = -1f
        private var fullHeight = -1f

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val linePath = Path()
        private val rect = RectF()

        fun setSceneOffset(ox: Float, oy: Float, fw: Float, fh: Float) {
            if (offsetX != ox || offsetY != oy || fullWidth != fw || fullHeight != fh) {
                offsetX = ox
                offsetY = oy
                fullWidth = fw
                fullHeight = fh
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = if (fullWidth > 0f) fullWidth else width.toFloat()
            val h = if (fullHeight > 0f) fullHeight else height.toFloat()
            if (w <= 1f || h <= 1f) return

            canvas.save()
            canvas.translate(offsetX, offsetY)

            // Base gradient
            paint.style = Paint.Style.FILL
            paint.shader = LinearGradient(
                0f, 0f, w, h,
                if (isDark) intArrayOf(0xFF0A1324.toInt(), 0xFF0D2036.toInt(), 0xFF17132B.toInt())
                else intArrayOf(0xFFEAF2FF.toInt(), 0xFFD9F7EC.toInt(), 0xFFFFF3DC.toInt()),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, h, paint)

            // Subtle street grid lines
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f
            paint.color = if (isDark) 0x26FFFFFF else 0x331D2D50
            val step = w / 7f
            var gx = step * 0.5f
            while (gx < w) {
                canvas.drawLine(gx, 0f, gx - h * 0.25f, h, paint)
                gx += step
            }
            canvas.drawLine(0f, h * 0.34f, w, h * 0.26f, paint)
            canvas.drawLine(0f, h * 0.72f, w, h * 0.64f, paint)

            // Colorful high-contrast orbs for chromatic dispersion + vibrancy testing
            drawOrb(canvas, w * 0.20f, h * 0.36f, h * 0.44f, 0xFF276EF1.toInt())
            drawOrb(canvas, w * 0.52f, h * 0.68f, h * 0.46f, 0xFF06C167.toInt())
            drawOrb(canvas, w * 0.80f, h * 0.38f, h * 0.42f, 0xFFFFC043.toInt())
            drawOrb(canvas, w * 0.38f, h * 0.22f, h * 0.28f, 0xFFEF4444.toInt())

            // Glowing route line crossing behind the glass pill
            linePath.reset()
            linePath.moveTo(w * 0.04f, h * 0.82f)
            linePath.cubicTo(w * 0.32f, h * 0.18f, w * 0.66f, h * 0.90f, w * 0.96f, h * 0.26f)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 6f
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = if (isDark) 0xE6FFFFFF.toInt() else 0xCC111827.toInt()
            canvas.drawPath(linePath, paint)

            // Tiny crisp map-block rectangles
            paint.style = Paint.Style.FILL
            paint.color = if (isDark) 0x44FFFFFF else 0x55FFFFFF
            rect.set(w * 0.08f, h * 0.16f, w * 0.18f, h * 0.28f)
            canvas.drawRoundRect(rect, 6f, 6f, paint)
            rect.set(w * 0.64f, h * 0.14f, w * 0.78f, h * 0.26f)
            canvas.drawRoundRect(rect, 6f, 6f, paint)
            rect.set(w * 0.82f, h * 0.62f, w * 0.93f, h * 0.82f)
            canvas.drawRoundRect(rect, 6f, 6f, paint)

            canvas.restore()
        }

        private fun drawOrb(canvas: Canvas, cx: Float, cy: Float, radius: Float, color: Int) {
            paint.style = Paint.Style.FILL
            paint.shader = RadialGradient(
                cx, cy, radius,
                intArrayOf(color, Color.argb(0, Color.red(color), Color.green(color), Color.blue(color))),
                floatArrayOf(0.18f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, radius, paint)
            paint.shader = null
        }
    }
}
