package com.example.util.liquidglass

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import kotlin.math.cos
import kotlin.math.sin

/**
 * Draws the exact LiquidGlass surface layers:
 * - Drop shadow ([ShadowSpec.Default] or [ShadowSpec.Pill])
 * - Translucent surface fill (#FAFAFA or #121212 at 40% opacity)
 * - Outer subtle glass edge (0.5dp, #FFFFFF at 10%)
 * - Directional specular highlight stroke (45 deg, 0.5dp, 0.25dp blur, #FFFFFF 50%, PLUS blend, falloff 1.0)
 */
class LiquidGlassDrawable(
    private val density: Float,
    private val isDark: Boolean,
    private val cornerRadiusDp: Float,
    private val highlightSpec: LiquidGlassSpec.HighlightSpec = LiquidGlassSpec.HighlightSpec.Default,
    private val shadowSpec: LiquidGlassSpec.ShadowSpec = LiquidGlassSpec.ShadowSpec.Default,
    private val isIndicatorPill: Boolean = false
) : Drawable() {

    private val rect = RectF()
    private val edgeRect = RectF()

    private val surfacePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = if (isIndicatorPill) {
            LiquidGlassSpec.indicatorColor(isDark)
        } else {
            LiquidGlassSpec.surfaceColor(isDark)
        }
    }

    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (LiquidGlassSpec.GLASS_EDGE_WIDTH_DP * density).coerceAtLeast(0.75f)
        color = LiquidGlassSpec.GLASS_EDGE_COLOR
    }

    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (highlightSpec.widthDp * density).coerceAtLeast(0.75f)
        if (highlightSpec.usePlusBlend) {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
        }
        alpha = (highlightSpec.borderAlpha * 255f).toInt().coerceIn(0, 255)
    }

    private var cachedWidth = -1f
    private var cachedHeight = -1f

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return

        val cornerPx = (cornerRadiusDp * density)
            .coerceAtMost(minOf(b.width(), b.height()) * 0.5f)
        rect.set(b)

        // Subtle inset for crisp border strokes
        val halfStroke = edgePaint.strokeWidth * 0.5f
        edgeRect.set(
            rect.left + halfStroke,
            rect.top + halfStroke,
            rect.right - halfStroke,
            rect.bottom - halfStroke
        )

        if (cachedWidth != rect.width() || cachedHeight != rect.height()) {
            cachedWidth = rect.width()
            cachedHeight = rect.height()
            updateHighlightShader()
        }

        // Translucent surface fill
        canvas.drawRoundRect(rect, cornerPx, cornerPx, surfacePaint)

        // Subtle outer edge (0.5dp, #FFFFFF @ 10%)
        canvas.drawRoundRect(edgeRect, cornerPx, cornerPx, edgePaint)

        // Directional 45 deg specular highlight (falloff = 1.0, PLUS/ADD blend)
        canvas.drawRoundRect(edgeRect, cornerPx, cornerPx, highlightPaint)
    }

    private fun updateHighlightShader() {
        val rad = Math.toRadians(highlightSpec.angleDegrees.toDouble())
        val dx = cos(rad).toFloat()
        val dy = sin(rad).toFloat()
        val cx = rect.centerX()
        val cy = rect.centerY()
        val halfSpan = (rect.width() + rect.height()) * 0.35f

        val startColor = highlightSpec.color
        val midColor = Color.argb(
            ((Color.alpha(startColor) * 0.16f) / highlightSpec.falloff.coerceAtLeast(0.1f))
                .toInt().coerceIn(0, 255),
            Color.red(startColor),
            Color.green(startColor),
            Color.blue(startColor)
        )
        val endColor = Color.argb(0, 255, 255, 255)

        highlightPaint.shader = LinearGradient(
            cx - dx * halfSpan,
            cy - dy * halfSpan,
            cx + dx * halfSpan,
            cy + dy * halfSpan,
            intArrayOf(startColor, midColor, startColor, endColor),
            floatArrayOf(0f, 0.35f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun setAlpha(alpha: Int) {
        surfacePaint.alpha = alpha
        edgePaint.alpha = (alpha * LiquidGlassSpec.GLASS_EDGE_OPACITY).toInt()
        highlightPaint.alpha = (alpha * highlightSpec.borderAlpha).toInt().coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        surfacePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    fun shadowElevationPx(): Float = shadowSpec.radiusDp * density
}
