package com.example.ui.widget

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.View
import com.example.util.ThemeManager

/**
 * Multi-layered Fade-to-Blur Liquid Glass canopy for the top screen edge.
 * Combines a 6-stop Gaussian atmospheric fade, subtle frosted cyan/ice Liquid Glass
 * refractions, and hardware RenderEffect blur (Android 12+) so the map melts cleanly
 * into the status bar and top bezel in both Day and Night themes without hard banding.
 */
class LiquidGlassTopFadeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val baseMistPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frostedSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val leftRefractionPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rightRefractionPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var useDarkGlass: Boolean = ThemeManager.isNightModeActive(context)

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !"robolectric".equals(Build.FINGERPRINT, ignoreCase = true)
        ) {
            val blurPx = 18f * resources.displayMetrics.density
            setRenderEffect(
                RenderEffect.createBlurEffect(
                    blurPx,
                    blurPx,
                    Shader.TileMode.CLAMP
                )
            )
        }
    }

    fun setUseDarkGlass(isDark: Boolean) {
        if (useDarkGlass == isDark) return
        useDarkGlass = isDark
        rebuildShaders(width, height)
        invalidate()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        rebuildShaders(width, height)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShaders(w, h)
    }

    private fun rebuildShaders(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return

        val widthF = w.toFloat()
        val heightF = h.toFloat()

        if (useDarkGlass) {
            // Uber Night: Pure Obsidian OLED fade
            baseMistPaint.shader = LinearGradient(
                0f,
                0f,
                0f,
                heightF,
                intArrayOf(
                    Color.argb(238, 0, 0, 0),
                    Color.argb(196, 8, 8, 8),
                    Color.argb(128, 14, 14, 14),
                    Color.argb(56, 20, 20, 20),
                    Color.argb(16, 20, 20, 20),
                    Color.argb(0, 0, 0, 0)
                ),
                floatArrayOf(0f, 0.24f, 0.50f, 0.72f, 0.88f, 1.0f),
                Shader.TileMode.CLAMP
            )

            frostedSheenPaint.shader = LinearGradient(
                0f,
                0f,
                0f,
                heightF * 0.52f,
                intArrayOf(
                    Color.argb(24, 255, 255, 255),
                    Color.argb(8, 255, 255, 255),
                    Color.argb(0, 255, 255, 255)
                ),
                floatArrayOf(0f, 0.45f, 1.0f),
                Shader.TileMode.CLAMP
            )

            leftRefractionPaint.shader = RadialGradient(
                widthF * 0.22f,
                heightF * 0.14f,
                (widthF * 0.48f).coerceAtLeast(1f),
                intArrayOf(
                    Color.argb(18, 255, 255, 255),
                    Color.argb(6, 255, 255, 255),
                    Color.argb(0, 255, 255, 255)
                ),
                floatArrayOf(0f, 0.55f, 1.0f),
                Shader.TileMode.CLAMP
            )

            rightRefractionPaint.shader = RadialGradient(
                widthF * 0.82f,
                heightF * 0.10f,
                (widthF * 0.42f).coerceAtLeast(1f),
                intArrayOf(
                    Color.argb(16, 255, 255, 255),
                    Color.argb(4, 255, 255, 255),
                    Color.argb(0, 255, 255, 255)
                ),
                floatArrayOf(0f, 0.52f, 1.0f),
                Shader.TileMode.CLAMP
            )
        } else {
            // Uber Day: Crisp Pure White porcelain mist
            baseMistPaint.shader = LinearGradient(
                0f,
                0f,
                0f,
                heightF,
                intArrayOf(
                    Color.argb(240, 255, 255, 255),
                    Color.argb(196, 255, 255, 255),
                    Color.argb(128, 255, 255, 255),
                    Color.argb(52, 255, 255, 255),
                    Color.argb(14, 255, 255, 255),
                    Color.argb(0, 255, 255, 255)
                ),
                floatArrayOf(0f, 0.24f, 0.50f, 0.72f, 0.88f, 1.0f),
                Shader.TileMode.CLAMP
            )

            frostedSheenPaint.shader = LinearGradient(
                0f,
                0f,
                0f,
                heightF * 0.52f,
                intArrayOf(
                    Color.argb(64, 255, 255, 255),
                    Color.argb(16, 243, 243, 243),
                    Color.argb(0, 255, 255, 255)
                ),
                floatArrayOf(0f, 0.45f, 1.0f),
                Shader.TileMode.CLAMP
            )

            leftRefractionPaint.shader = RadialGradient(
                widthF * 0.22f,
                heightF * 0.14f,
                (widthF * 0.48f).coerceAtLeast(1f),
                intArrayOf(
                    Color.argb(20, 255, 255, 255),
                    Color.argb(6, 255, 255, 255),
                    Color.argb(0, 255, 255, 255)
                ),
                floatArrayOf(0f, 0.55f, 1.0f),
                Shader.TileMode.CLAMP
            )

            rightRefractionPaint.shader = RadialGradient(
                widthF * 0.82f,
                heightF * 0.10f,
                (widthF * 0.42f).coerceAtLeast(1f),
                intArrayOf(
                    Color.argb(24, 255, 255, 255),
                    Color.argb(6, 243, 243, 243),
                    Color.argb(0, 255, 255, 255)
                ),
                floatArrayOf(0f, 0.52f, 1.0f),
                Shader.TileMode.CLAMP
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawRect(0f, 0f, w, h, baseMistPaint)
        canvas.drawRect(0f, 0f, w, h * 0.52f, frostedSheenPaint)
        canvas.drawRect(0f, 0f, w, h * 0.85f, leftRefractionPaint)
        canvas.drawRect(0f, 0f, w, h * 0.85f, rightRefractionPaint)
    }
}
