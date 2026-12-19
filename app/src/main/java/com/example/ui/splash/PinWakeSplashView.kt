package com.example.ui.splash

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import androidx.core.content.res.ResourcesCompat
import com.example.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Full-screen launch animation modeled after a modern dark-teal ride-app intro:
 * 1. Tilted city street grid & dark river curve fade in over a deep obsidian-teal canvas.
 * 2. A glowing neon-mint route draws itself to the center anchor point with a bright comet tip.
 * 3. Concentric radar ripples expand from the anchor as the hollow glowing pin springs up.
 * 4. The route dims away, the pin morphs into a solid mint brand badge and glides left,
 *    revealing the bold "Pin Wake" geometric wordmark.
 * 5. Smoothly fades and scales out to reveal the live MainActivity map underneath.
 */
class PinWakeSplashView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onFinished: (() -> Unit)? = null

    private var animator: ValueAnimator? = null
    private var dismissAnimator: ValueAnimator? = null
    private var progress: Float = 0f
    private var isFinishingOut = false

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity

    // Palette matching the dark obsidian-teal & neon mint aesthetic
    private val bgDeep = Color.parseColor("#041619")
    private val bgMid = Color.parseColor("#072226")
    private val bgCenter = Color.parseColor("#0D363B")
    private val riverColor = Color.parseColor("#021114")
    private val gridMajorColor = Color.parseColor("#47C7B7")
    private val gridMinorColor = Color.parseColor("#2A837C")
    private val mintNeon = Color.parseColor("#3BF2C4")
    private val mintBright = Color.parseColor("#8CFFE2")
    private val mintBadge = Color.parseColor("#43EDC4")
    private val badgeMarkColor = Color.parseColor("#041D20")
    private val wordmarkColor = Color.parseColor("#FFFFFF")

    // Cached Paints (zero allocations in onDraw)
    private val bgPaint = Paint(Paint.DITHER_FLAG)
    private val glowOverlayPaint = Paint(Paint.DITHER_FLAG)
    private val riverPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = riverColor
    }
    private val gridMajorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = gridMajorColor
    }
    private val gridMinorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = gridMinorColor
    }
    private val routePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val pinStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val pinFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val innerMarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = badgeMarkColor
    }
    private val haloGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val wordmarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = wordmarkColor
        textAlign = Paint.Align.LEFT
        letterSpacing = -0.035f
        typeface = loadBrandTypeface(context)
    }

    // Cached Geometry
    private var viewW = 0f
    private var viewH = 0f
    private var anchorX = 0f
    private var anchorY = 0f
    private var pinOutlineHeight = 0f
    private var badgeSize = 0f
    private var routePath = Path()
    private var routePartialPath = Path()
    private var routeMeasure = PathMeasure()
    private var routeLength = 0f
    private val posScratch = FloatArray(2)
    private val tanScratch = FloatArray(2)
    private var riverPath = Path()
    private var mapGridMajorPath = Path()
    private var mapGridMinorPath = Path()
    private var outlinePinPath = Path()
    private var badgePinPath = Path()
    private var badgeMarkPath = Path()
    private val blockRects = ArrayList<RectF>(14)
    private var wordmarkWidth = 0f
    private var wordmarkTextSize = 0f
    private var wordmarkBaselineOffset = 0f
    private var lockupGap = 0f

    private var anchorGlowShader: Shader? = null
    private var tipGlowShader: Shader? = null

    private val routeEase = PathInterpolator(0.32f, 0.0f, 0.18f, 1.0f)
    private val morphEase = PathInterpolator(0.25f, 0.1f, 0.25f, 1.0f)

    private val brandWord = "Pin Wake"

    init {
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        setBackgroundColor(bgDeep)
    }

    private fun loadBrandTypeface(context: Context): Typeface {
        val loaded = runCatching {
            ResourcesCompat.getFont(context, R.font.space_grotesk)
        }.getOrNull()
        return if (loaded != null) {
            Typeface.create(loaded, Typeface.BOLD)
        } else {
            Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN) {
            skipSmoothly()
            return true
        }
        return super.onTouchEvent(event)
    }

    fun startAnimation() {
        if (animator?.isRunning == true || isFinishingOut) return
        progress = 0f
        alpha = 1f
        scaleX = 1f
        scaleY = 1f
        visibility = VISIBLE

        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = TOTAL_DURATION_MS
            interpolator = LinearInterpolator()
            addUpdateListener { va ->
                val p = va.animatedValue as Float
                progress = p
                val exitT = stage(p, 0.83f, 1.00f)
                alpha = (1f - easeOutCubic(exitT)).coerceIn(0f, 1f)
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (!isFinishingOut) {
                        isFinishingOut = true
                        visibility = GONE
                        onFinished?.invoke()
                    }
                }
            })
            start()
        }
    }

    fun skipSmoothly() {
        if (isFinishingOut) return
        isFinishingOut = true
        animator?.cancel()
        dismissAnimator?.cancel()
        dismissAnimator = ValueAnimator.ofFloat(alpha, 0f).apply {
            duration = 180L
            addUpdateListener {
                val a = it.animatedValue as Float
                alpha = a
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    visibility = GONE
                    onFinished?.invoke()
                }
            })
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        dismissAnimator?.cancel()
        animator = null
        dismissAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        viewW = w.toFloat()
        viewH = h.toFloat()

        anchorX = viewW * 0.5f
        anchorY = viewH * 0.50f

        val minDim = min(viewW, viewH)
        pinOutlineHeight = (minDim * 0.14f).coerceIn(48f * density, 76f * density)
        badgeSize = (minDim * 0.125f).coerceIn(44f * density, 62f * density)

        // Wordmark sizing tuned to match the bold balanced lockup ratio
        wordmarkTextSize = (minDim * 0.108f).coerceIn(34f * scaledDensity, 52f * scaledDensity)
        wordmarkPaint.textSize = wordmarkTextSize
        wordmarkWidth = wordmarkPaint.measureText(brandWord)
        val fm = wordmarkPaint.fontMetrics
        wordmarkBaselineOffset = -(fm.ascent + fm.descent) * 0.5f
        lockupGap = 13f * density

        // Background gradients
        bgPaint.shader = RadialGradient(
            viewW * 0.5f,
            viewH * 0.48f,
            max(viewW, viewH) * 0.72f,
            intArrayOf(bgCenter, bgMid, bgDeep),
            floatArrayOf(0f, 0.46f, 1f),
            Shader.TileMode.CLAMP
        )
        glowOverlayPaint.shader = LinearGradient(
            0f, 0f, 0f, viewH,
            intArrayOf(Color.parseColor("#220D3B3F"), Color.TRANSPARENT, Color.parseColor("#33020D0F")),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )

        anchorGlowShader = RadialGradient(
            0f, 0f, 52f * density,
            intArrayOf(
                Color.argb(185, 165, 255, 232),
                Color.argb(85, 59, 242, 196),
                Color.argb(0, 59, 242, 196)
            ),
            floatArrayOf(0f, 0.35f, 1f),
            Shader.TileMode.CLAMP
        )
        tipGlowShader = RadialGradient(
            0f, 0f, 28f * density,
            intArrayOf(
                Color.argb(255, 235, 255, 250),
                Color.argb(150, 59, 242, 196),
                Color.argb(0, 59, 242, 196)
            ),
            floatArrayOf(0f, 0.32f, 1f),
            Shader.TileMode.CLAMP
        )

        buildMapBackgroundGeometry()
        buildRoutePath()
        buildPinGeometry()
    }

    private fun buildMapBackgroundGeometry() {
        val w = viewW
        val h = viewH
        val maxSpan = hypot(w, h)

        // Smooth winding dark river band sweeping across the upper third (like frame 00:02)
        riverPath.reset()
        riverPath.moveTo(-w * 0.15f, h * 0.25f)
        riverPath.cubicTo(
            w * 0.18f, h * 0.29f,
            w * 0.42f, h * 0.18f,
            w * 0.68f, h * 0.24f
        )
        riverPath.cubicTo(
            w * 0.88f, h * 0.28f,
            w * 1.05f, h * 0.20f,
            w * 1.18f, h * 0.22f
        )
        riverPaint.strokeWidth = max(26f * density, h * 0.044f)

        // Stylized angled street grid centered around (anchorX, anchorY)
        mapGridMajorPath.reset()
        mapGridMinorPath.reset()
        blockRects.clear()

        val half = maxSpan * 0.68f
        val stepMajor = max(72f * density, min(w, h) * 0.24f)
        val stepMinor = stepMajor * 0.5f

        var x = -half
        var colIdx = 0
        while (x <= half) {
            if (colIdx % 2 == 0) {
                mapGridMajorPath.moveTo(x, -half)
                mapGridMajorPath.lineTo(x, half)
            } else {
                mapGridMinorPath.moveTo(x, -half)
                mapGridMinorPath.lineTo(x, half)
            }
            x += stepMinor
            colIdx++
        }

        var y = -half
        var rowIdx = 0
        while (y <= half) {
            if (rowIdx % 2 == 0) {
                mapGridMajorPath.moveTo(-half, y)
                mapGridMajorPath.lineTo(half, y)
            } else {
                mapGridMinorPath.moveTo(-half, y)
                mapGridMinorPath.lineTo(half, y)
            }
            y += stepMinor
            rowIdx++
        }

        // Subtle tilted diagonal arterial avenues
        mapGridMajorPath.moveTo(-half, -half * 0.3f)
        mapGridMajorPath.lineTo(half, half * 0.58f)
        mapGridMajorPath.moveTo(-half * 0.8f, half * 0.62f)
        mapGridMajorPath.lineTo(half * 0.9f, -half * 0.54f)

        // Subtle city block highlights
        val blockSize = stepMinor * 0.72f
        val offsets = arrayOf(
            -2.1f to -1.3f, -1.0f to -2.2f, 0.4f to -1.6f, 1.5f to -0.8f,
            -2.2f to 0.5f, -0.9f to 0.9f, 0.6f to 0.7f, 1.6f to 1.2f,
            -0.2f to 1.9f, -1.8f to 1.8f
        )
        for ((ox, oy) in offsets) {
            val bx = ox * stepMinor
            val by = oy * stepMinor
            blockRects.add(RectF(bx, by, bx + blockSize, by + blockSize * 0.76f))
        }
    }

    /**
     * Builds the exact angular S-elbow neon route curving into the anchor tip
     * just like frames 00:01–00:02 of the reference video.
     */
    private fun buildRoutePath() {
        val w = viewW
        val h = viewH
        val r = (min(w, h) * 0.045f).coerceIn(14f * density, 24f * density)

        val p0x = anchorX - w * 0.14f
        val p0y = anchorY + h * 0.165f
        val p1x = anchorX - w * 0.11f
        val p1y = anchorY + h * 0.088f
        val p2x = anchorX + w * 0.255f
        val p2y = anchorY + h * 0.072f
        val p3x = anchorX + w * 0.235f
        val p3y = anchorY + h * 0.024f
        val p4x = anchorX + w * 0.005f
        val p4y = anchorY + h * 0.030f
        val p5x = anchorX
        val p5y = anchorY

        val pts = arrayOf(
            p0x to p0y,
            p1x to p1y,
            p2x to p2y,
            p3x to p3y,
            p4x to p4y,
            p5x to p5y
        )

        routePath.reset()
        routePath.moveTo(pts[0].first, pts[0].second)
        for (i in 1 until pts.size - 1) {
            val prev = pts[i - 1]
            val curr = pts[i]
            val next = pts[i + 1]

            val dx1 = curr.first - prev.first
            val dy1 = curr.second - prev.second
            val len1 = hypot(dx1, dy1).coerceAtLeast(1f)

            val dx2 = next.first - curr.first
            val dy2 = next.second - curr.second
            val len2 = hypot(dx2, dy2).coerceAtLeast(1f)

            val cr = min(r, min(len1, len2) * 0.42f)
            val startX = curr.first - (dx1 / len1) * cr
            val startY = curr.second - (dy1 / len1) * cr
            val endX = curr.first + (dx2 / len2) * cr
            val endY = curr.second + (dy2 / len2) * cr

            routePath.lineTo(startX, startY)
            routePath.quadTo(curr.first, curr.second, endX, endY)
        }
        routePath.lineTo(pts.last().first, pts.last().second)

        routeMeasure.setPath(routePath, false)
        routeLength = routeMeasure.length
    }

    private fun buildPinGeometry() {
        // 1. Hollow glowing teardrop outline (tip sits exactly at origin 0,0)
        outlinePinPath.reset()
        val h = pinOutlineHeight
        val r = h * 0.34f
        val cy = -h * 0.62f
        buildTeardropPath(outlinePinPath, 0f, cy, r, tipY = -h * 0.08f)

        // 2. Solid mint brand badge teardrop (centered vertically around 0,0 for lockup)
        badgePinPath.reset()
        val br = badgeSize * 0.44f
        val bcy = -badgeSize * 0.06f
        val bTipY = badgeSize * 0.46f
        buildTeardropPath(badgePinPath, 0f, bcy, br, tipY = bTipY)

        // Crisp stylized double-slant mark inside the badge (Pin Wake emblem)
        badgeMarkPath.reset()
        val mw = br * 0.90f
        val mh = br * 0.72f
        val slant = br * 0.24f
        // Left wake stroke
        badgeMarkPath.moveTo(-mw * 0.50f + slant * 0.4f, bcy - mh * 0.50f)
        badgeMarkPath.lineTo(-mw * 0.05f + slant * 0.4f, bcy - mh * 0.50f)
        badgeMarkPath.lineTo(-mw * 0.20f - slant * 0.35f, bcy + mh * 0.50f)
        badgeMarkPath.lineTo(-mw * 0.64f - slant * 0.35f, bcy + mh * 0.50f)
        badgeMarkPath.close()
        // Right wake stroke (slightly taller forward)
        badgeMarkPath.moveTo(mw * 0.10f + slant * 0.4f, bcy - mh * 0.50f)
        badgeMarkPath.lineTo(mw * 0.58f + slant * 0.4f, bcy - mh * 0.50f)
        badgeMarkPath.lineTo(mw * 0.36f - slant * 0.35f, bcy + mh * 0.50f)
        badgeMarkPath.lineTo(-mw * 0.06f - slant * 0.35f, bcy + mh * 0.50f)
        badgeMarkPath.close()
    }

    private fun buildTeardropPath(path: Path, cx: Float, cy: Float, r: Float, tipY: Float) {
        val oval = RectF(cx - r, cy - r, cx + r, cy + r)
        path.moveTo(cx, tipY)
        path.cubicTo(
            cx - r * 0.34f, cy + r * 1.16f,
            cx - r, cy + r * 0.62f,
            cx - r, cy
        )
        path.arcTo(oval, 180f, 180f, false)
        path.cubicTo(
            cx + r, cy + r * 0.62f,
            cx + r * 0.34f, cy + r * 1.16f,
            cx, tipY
        )
        path.close()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (viewW <= 0f || viewH <= 0f) return

        // Global exit transition (0.83 -> 1.00): smooth fade + subtle zoom revealing live map
        val exitT = stage(progress, 0.83f, 1.00f)
        val exitEase = easeOutCubic(exitT)
        val contentAlpha = (1f - exitEase).coerceIn(0f, 1f)
        if (contentAlpha <= 0.001f) return

        // 1. Background radial dark-teal canvas
        canvas.drawRect(0f, 0f, viewW, viewH, bgPaint)
        canvas.drawRect(0f, 0f, viewW, viewH, glowOverlayPaint)

        // Subtle zoom-out on exit
        val sceneScale = 1f + exitEase * 0.045f
        canvas.save()
        canvas.scale(sceneScale, sceneScale, viewW * 0.5f, viewH * 0.5f)

        // 2. Stylized map grid + river band (fade in early, soften during logo lockup)
        val mapFadeIn = easeOutCubic(stage(progress, 0.03f, 0.24f))
        val mapDim = 1f - 0.56f * easeInOutCubic(stage(progress, 0.56f, 0.72f))
        val mapAlpha = mapFadeIn * mapDim

        if (mapAlpha > 0.01f) {
            drawMapBackground(canvas, mapAlpha)
        }

        // 3. Large serene concentric backdrop ring behind final logo (matches frame 00:03)
        val haloRingFadeIn = easeOutCubic(stage(progress, 0.34f, 0.52f))
        val haloRingRadius = min(viewW, viewH) * 0.30f
        if (haloRingFadeIn > 0.01f) {
            ripplePaint.color = mintNeon
            ripplePaint.strokeWidth = 1.2f * density
            ripplePaint.alpha = (haloRingFadeIn * (0.14f - 0.04f * exitEase) * 255f).toInt()
            canvas.drawCircle(anchorX, anchorY, haloRingRadius, ripplePaint)

            val innerHaloAlpha = easeInOutCubic(stage(progress, 0.34f, 0.50f)) *
                (1f - 0.65f * stage(progress, 0.58f, 0.75f))
            if (innerHaloAlpha > 0.01f) {
                ripplePaint.strokeWidth = 1f * density
                ripplePaint.alpha = (innerHaloAlpha * 0.22f * 255f).toInt()
                canvas.drawCircle(anchorX, anchorY, min(viewW, viewH) * 0.145f, ripplePaint)
            }
        }

        // 4. Route line drawing + bright neon comet head (0.07 -> 0.40 draw, fade out 0.53 -> 0.67)
        val drawT = routeEase.getInterpolation(stage(progress, 0.07f, 0.39f))
        val routeFadeOut = 1f - easeInOutCubic(stage(progress, 0.53f, 0.68f))
        if (drawT > 0.005f && routeFadeOut > 0.01f && routeLength > 0f) {
            drawNeonRoute(canvas, drawT, routeFadeOut)
        }

        // 5. Anchor impact flash + expanding concentric radar rings
        val ripple1T = stage(progress, 0.35f, 0.64f)
        if (ripple1T in 0.001f..0.999f) {
            val r = (12f + easeOutCubic(ripple1T) * 74f) * density
            ripplePaint.color = mintBright
            ripplePaint.strokeWidth = 1.4f * density
            ripplePaint.alpha = ((1f - ripple1T) * 0.50f * 255f).toInt()
            canvas.drawCircle(anchorX, anchorY, r, ripplePaint)
        }
        val ripple2T = stage(progress, 0.41f, 0.72f)
        if (ripple2T in 0.001f..0.999f) {
            val r = (14f + easeOutCubic(ripple2T) * 108f) * density
            ripplePaint.color = mintNeon
            ripplePaint.strokeWidth = 1.1f * density
            ripplePaint.alpha = ((1f - ripple2T) * 0.34f * 255f).toInt()
            canvas.drawCircle(anchorX, anchorY, r, ripplePaint)
        }

        // 6. Anchor glowing dot
        val dotIn = easeOutCubic(stage(progress, 0.33f, 0.41f))
        val dotOut = 1f - easeInOutCubic(stage(progress, 0.54f, 0.65f))
        val dotAlpha = dotIn * dotOut
        if (dotAlpha > 0.01f) {
            canvas.save()
            canvas.translate(anchorX, anchorY)
            haloGlowPaint.shader = anchorGlowShader
            haloGlowPaint.alpha = (dotAlpha * 235f).toInt()
            canvas.drawCircle(0f, 0f, 44f * density, haloGlowPaint)

            dotPaint.color = mintNeon
            dotPaint.alpha = (dotAlpha * 165f).toInt()
            canvas.drawCircle(0f, 0f, 10.5f * density, dotPaint)

            dotPaint.color = Color.WHITE
            dotPaint.alpha = (dotAlpha * 255f).toInt()
            canvas.drawCircle(0f, 0f, 4.6f * density, dotPaint)
            canvas.restore()
        }

        // 7. Phase A: Glowing hollow outlined pin pops up over anchor dot (0.37 -> 0.55)
        val outlinePopT = stage(progress, 0.37f, 0.53f)
        val outlineScale = springOvershoot(outlinePopT)
        val morphT = morphEase.getInterpolation(stage(progress, 0.55f, 0.72f))
        val outlineAlpha = (if (outlinePopT > 0f) 1f else 0f) * (1f - easeInOutCubic(stage(progress, 0.55f, 0.66f)))

        val totalLockupWidth = badgeSize + lockupGap + wordmarkWidth
        val lockupStartX = viewW * 0.5f - totalLockupWidth * 0.5f
        val targetBadgeCenterX = lockupStartX + badgeSize * 0.5f
        val badgeCenterX = lerp(anchorX, targetBadgeCenterX, morphT)
        val badgeCenterY = anchorY

        if (outlineAlpha > 0.01f && outlineScale > 0.01f) {
            drawGlowingOutlinePin(canvas, anchorX, anchorY, outlineScale, outlineAlpha)
        }

        // 8. Phase B: Solid mint badge pin glides left + "Pin Wake" wordmark slides out (0.55 -> 0.80)
        val badgeFadeIn = easeOutCubic(stage(progress, 0.54f, 0.63f))
        if (badgeFadeIn > 0.01f) {
            val badgeStartY = anchorY - pinOutlineHeight * 0.32f
            val curBadgeY = lerp(badgeStartY, badgeCenterY, morphT)
            val curBadgeScale = lerp(0.84f, 1.0f, easeOutBack(morphT))

            canvas.save()
            canvas.translate(badgeCenterX, curBadgeY)
            canvas.scale(curBadgeScale, curBadgeScale)

            // Soft mint ambient glow behind brand badge
            haloGlowPaint.shader = anchorGlowShader
            haloGlowPaint.alpha = (badgeFadeIn * 78f).toInt()
            canvas.drawCircle(0f, 0f, badgeSize * 0.95f, haloGlowPaint)

            pinFillPaint.color = mintBadge
            pinFillPaint.alpha = (badgeFadeIn * 255f).toInt()
            canvas.drawPath(badgePinPath, pinFillPaint)

            innerMarkPaint.color = badgeMarkColor
            innerMarkPaint.alpha = (badgeFadeIn * 255f).toInt()
            canvas.drawPath(badgeMarkPath, innerMarkPaint)
            canvas.restore()
        }

        // Wordmark reveal (LTR strictly for brand name "Pin Wake")
        val textT = easeOutCubic(stage(progress, 0.61f, 0.78f))
        if (textT > 0.01f) {
            val textX = lockupStartX + badgeSize + lockupGap
            val slideOffset = (1f - textT) * (-22f * density)
            val baselineY = anchorY + wordmarkBaselineOffset

            canvas.save()
            canvas.clipRect(
                textX - 4f * density,
                anchorY - wordmarkTextSize * 1.15f,
                viewW,
                anchorY + wordmarkTextSize * 0.85f
            )
            wordmarkPaint.alpha = (textT * 255f).toInt()
            canvas.drawText(brandWord, textX + slideOffset, baselineY, wordmarkPaint)
            canvas.restore()
        }

        canvas.restore()
    }

    private fun drawMapBackground(canvas: Canvas, alphaFactor: Float) {
        // Dark sweeping river curve
        riverPaint.alpha = (alphaFactor * 165f).toInt()
        canvas.drawPath(riverPath, riverPaint)

        // Subtle tilted grid
        canvas.save()
        canvas.translate(anchorX, anchorY)
        canvas.rotate(-15f)

        // City blocks fill
        pinFillPaint.color = gridMinorColor
        pinFillPaint.alpha = (alphaFactor * 20f).toInt()
        for (rect in blockRects) {
            canvas.drawRoundRect(rect, 3f * density, 3f * density, pinFillPaint)
        }

        gridMinorPaint.strokeWidth = 0.8f * density
        gridMinorPaint.alpha = (alphaFactor * 26f).toInt()
        canvas.drawPath(mapGridMinorPath, gridMinorPaint)

        gridMajorPaint.strokeWidth = 1.1f * density
        gridMajorPaint.alpha = (alphaFactor * 44f).toInt()
        canvas.drawPath(mapGridMajorPath, gridMajorPaint)
        canvas.restore()
    }

    private fun drawNeonRoute(canvas: Canvas, drawT: Float, fadeOut: Float) {
        val stopDist = routeLength * drawT
        routePartialPath.reset()
        routeMeasure.getSegment(0f, stopDist, routePartialPath, true)

        val baseStroke = 2.6f * density

        // Multi-pass bloom for crisp 60-120fps hardware-accelerated neon glow
        routePaint.color = mintNeon
        routePaint.strokeWidth = baseStroke * 4.8f
        routePaint.alpha = (fadeOut * 28f).toInt()
        canvas.drawPath(routePartialPath, routePaint)

        routePaint.strokeWidth = baseStroke * 2.5f
        routePaint.alpha = (fadeOut * 66f).toInt()
        canvas.drawPath(routePartialPath, routePaint)

        routePaint.color = mintBright
        routePaint.strokeWidth = baseStroke * 1.15f
        routePaint.alpha = (fadeOut * 235f).toInt()
        canvas.drawPath(routePartialPath, routePaint)

        routePaint.color = Color.WHITE
        routePaint.strokeWidth = baseStroke * 0.44f
        routePaint.alpha = (fadeOut * 195f).toInt()
        canvas.drawPath(routePartialPath, routePaint)

        // Glowing head comet dot racing to destination
        if (drawT < 0.99f && routeMeasure.getPosTan(stopDist, posScratch, tanScratch)) {
            canvas.save()
            canvas.translate(posScratch[0], posScratch[1])
            haloGlowPaint.shader = tipGlowShader
            haloGlowPaint.alpha = (fadeOut * 240f).toInt()
            canvas.drawCircle(0f, 0f, 22f * density, haloGlowPaint)
            dotPaint.color = Color.WHITE
            dotPaint.alpha = (fadeOut * 255f).toInt()
            canvas.drawCircle(0f, 0f, 3.6f * density, dotPaint)
            canvas.restore()
        }
    }

    private fun drawGlowingOutlinePin(
        canvas: Canvas,
        x: Float,
        y: Float,
        scale: Float,
        alphaFactor: Float
    ) {
        val h = pinOutlineHeight
        val r = h * 0.34f
        val cy = -h * 0.62f
        val strokeBase = 4.6f * density

        canvas.save()
        canvas.translate(x, y)
        canvas.scale(scale, scale)

        // Soft inner translucent tint so pin feels glass-filled
        pinFillPaint.color = Color.parseColor("#0B3538")
        pinFillPaint.alpha = (alphaFactor * 165f).toInt()
        canvas.drawPath(outlinePinPath, pinFillPaint)

        // Outer neon bloom strokes
        pinStrokePaint.color = mintNeon
        pinStrokePaint.strokeWidth = strokeBase * 2.7f
        pinStrokePaint.alpha = (alphaFactor * 36f).toInt()
        canvas.drawPath(outlinePinPath, pinStrokePaint)

        pinStrokePaint.strokeWidth = strokeBase * 1.55f
        pinStrokePaint.alpha = (alphaFactor * 92f).toInt()
        canvas.drawPath(outlinePinPath, pinStrokePaint)

        pinStrokePaint.color = mintBright
        pinStrokePaint.strokeWidth = strokeBase
        pinStrokePaint.alpha = (alphaFactor * 255f).toInt()
        canvas.drawPath(outlinePinPath, pinStrokePaint)

        // Crisp inner pin center circle (hollow ring look)
        pinStrokePaint.color = mintBright
        pinStrokePaint.strokeWidth = 2.6f * density
        pinStrokePaint.alpha = (alphaFactor * 235f).toInt()
        canvas.drawCircle(0f, cy, r * 0.38f, pinStrokePaint)

        canvas.restore()
    }

    private fun stage(p: Float, start: Float, end: Float): Float {
        if (end <= start) return if (p >= end) 1f else 0f
        return ((p - start) / (end - start)).coerceIn(0f, 1f)
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun easeOutCubic(t: Float): Float {
        val u = 1f - t.coerceIn(0f, 1f)
        return 1f - u * u * u
    }

    private fun easeInOutCubic(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return if (c < 0.5f) {
            4f * c * c * c
        } else {
            val f = -2f * c + 2f
            1f - (f * f * f) * 0.5f
        }
    }

    private fun easeOutBack(t: Float): Float {
        val c1 = 1.45f
        val c3 = c1 + 1f
        val u = t.coerceIn(0f, 1f) - 1f
        return 1f + c3 * u * u * u + c1 * u * u
    }

    private fun springOvershoot(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        if (c == 0f || c == 1f) return c
        return (1f - cos(c * PI * 1.15f).toFloat() * (1f - c) * (1f - c)).coerceAtLeast(0f) +
            sin(c * PI).toFloat() * 0.14f * (1f - c)
    }

    companion object {
        const val TOTAL_DURATION_MS = 2750L
    }
}
