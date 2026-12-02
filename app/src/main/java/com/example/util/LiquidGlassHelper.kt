package com.example.util

import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import androidx.annotation.DrawableRes
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.example.R
import eightbitlab.com.blurview.BlurTarget
import eightbitlab.com.blurview.BlurView
import kotlin.math.min

const val LIQUID_GLASS_BLUR_RADIUS = 24f

/**
 * Real-time AGSL optical glass shader applied STRICTLY to the backdrop BlurView layer.
 * Keeps container borders, rounded shapes, and foreground text/icons 100% sharp and undistorted.
 */
private const val PINWAKE_LIQUID_GLASS_AGSL = """
uniform shader uBackground;
uniform float2 uResolution;
uniform float2 uGlassCenter;
uniform float2 uGlassHalfSize;
uniform float uCornerRadius;
uniform float uRefraction;
uniform float uEdgeFalloff;
uniform float uLensZoom;
uniform float uRefractionCurve;
uniform float uDispersion;
uniform float uSpecularRim;
uniform float uTintScrim;
uniform float uAccentGlow;
uniform float4 uAccentColor;

float sdRoundedBox(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r);
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

float2 roundedBoxNormal(float2 p, float2 b, float r) {
    float2 s = float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
    float2 q = abs(p) - b + float2(r);
    if (q.x > 0.0 && q.y > 0.0) {
        return normalize(q) * s;
    }
    return (q.x > q.y) ? float2(s.x, 0.0) : float2(0.0, s.y);
}

half4 main(float2 fragCoord) {
    float maxRadius = max(min(uGlassHalfSize.x, uGlassHalfSize.y) - 1.0, 1.0);
    float radius = clamp(uCornerRadius, 1.0, maxRadius);
    float2 localPos = fragCoord - uGlassCenter;
    float sdf = sdRoundedBox(localPos, uGlassHalfSize, radius);

    float2 maxCoord = max(uResolution - float2(1.0), float2(1.0));
    float minHalfDim = max(min(uGlassHalfSize.x, uGlassHalfSize.y), 1.0);
    float falloffWidth = max(minHalfDim * clamp(uEdgeFalloff, 0.05, 0.90), 1.0);
    float distFromEdge = max(-sdf, 0.0);
    float rawEdge = clamp(1.0 - (distFromEdge / falloffWidth), 0.0, 1.0);
    float edgeFactor = smoothstep(0.0, 1.0, rawEdge);

    // Guard pow() base > 0 to avoid GPU NaN in interior pixels
    float curvedEdge = (edgeFactor > 0.0001) ? pow(edgeFactor, max(uRefractionCurve, 0.1)) : 0.0;

    float2 normal = roundedBoxNormal(localPos, uGlassHalfSize, radius);
    float effectiveZoom = max(uLensZoom, 0.10);
    float2 magnifiedPos = uGlassCenter + (localPos / effectiveZoom);

    float refractionPx = uRefraction * curvedEdge * 38.0;
    float2 refractedPos = magnifiedPos - (normal * refractionPx);

    // Chromatic dispersion: separate RGB sampling along the outward edge normal on background only
    float dispPx = uDispersion * curvedEdge * (12.0 + uRefraction * 24.0);
    float2 sampleR = clamp(refractedPos - (normal * dispPx), float2(0.0), maxCoord);
    float2 sampleG = clamp(refractedPos, float2(0.0), maxCoord);
    float2 sampleB = clamp(refractedPos + (normal * dispPx), float2(0.0), maxCoord);

    half r = uBackground.eval(sampleR).r;
    half g = uBackground.eval(sampleG).g;
    half b = uBackground.eval(sampleB).b;
    half a = uBackground.eval(sampleG).a;
    half4 glassColor = half4(r, g, b, a);

    // Soft glass tint scrim, perimeter accent glow, and directional specular sheen on backdrop only
    glassColor.rgb = mix(glassColor.rgb, half3(0.95, 0.98, 1.0), half(clamp(uTintScrim, 0.0, 0.55)));

    float glowMask = (edgeFactor > 0.0001) ? pow(edgeFactor, 1.45) : 0.0;
    glassColor.rgb += half3(uAccentColor.rgb) * half(uAccentGlow * 0.24 * glowMask);

    float rimMask = smoothstep(3.2, 0.0, distFromEdge);
    float directional = clamp(0.60 - 0.40 * dot(normal, normalize(float2(0.65, 0.75))), 0.20, 1.0);
    glassColor.rgb += half3(1.0) * half(uSpecularRim * rimMask * directional * 0.60);

    // Preserve alpha completely so outer ViewOutlineProvider.BACKGROUND defines the exact container shape
    return glassColor;
}
"""

private data class LiquidGlassRenderConfig(
    val optics: LiquidGlassOptics,
    @DrawableRes val glassBackgroundRes: Int,
    @DrawableRes val fallbackBackgroundRes: Int,
    val overlayColor: Int,
    val isPureBackdropLens: Boolean,
    val accentColorInt: Int
)

/**
 * Configures real-time backdrop Liquid Glass on any [BlurView].
 *
 * - API 33+ with Liquid Glass enabled: Isolates backdrop blur + AGSL [RuntimeShader] optical
 *   refraction/zoom/dispersion onto an internal child index-0 [BlurView], renders the crisp
 *   container border/tint on a non-shader child index-1 [View], and leaves all foreground
 *   children (TextViews/ImageViews) and outer container outlines 100% sharp and undistorted.
 * - API 31–32 with Liquid Glass enabled: RenderEffect backdrop blur via [blurTarget] + drawable tint/stroke.
 * - API < 31 or when disabled in Settings: disables blur and optical RenderEffect, applying [fallbackBackgroundRes].
 */
fun BlurView.setupLiquidGlass(
    blurTarget: BlurTarget,
    @DrawableRes glassBackgroundRes: Int = R.drawable.glass_pill,
    @DrawableRes fallbackBackgroundRes: Int = R.drawable.glass_pill_fallback,
    blurRadius: Float = LIQUID_GLASS_BLUR_RADIUS,
    enabled: Boolean = PreAlertPreferences.isLiquidGlassEnabled(context),
    overlayColor: Int = Color.TRANSPARENT,
    @Suppress("UNUSED_PARAMETER") useDynamicCornerOutline: Boolean = false,
    isPureBackdropLens: Boolean = false,
    optics: LiquidGlassOptics = PreAlertPreferences.getLiquidGlassOptics(context),
    accentColorInt: Int = ContextCompat.getColor(context, R.color.accent_cyan)
): BlurView {
    val effectiveBlur = if (blurRadius == LIQUID_GLASS_BLUR_RADIUS) {
        optics.blurIntensityDp
    } else {
        blurRadius
    }.coerceAtLeast(1f)

    // Always lock container geometry to its fixed XML drawable outline
    outlineProvider = ViewOutlineProvider.BACKGROUND
    clipToOutline = true

    val isRobolectric = "robolectric".equals(Build.FINGERPRINT, ignoreCase = true)
    val supportsRealtimeBlur = enabled &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        !isRobolectric

    val config = LiquidGlassRenderConfig(
        optics = optics,
        glassBackgroundRes = glassBackgroundRes,
        fallbackBackgroundRes = fallbackBackgroundRes,
        overlayColor = overlayColor,
        isPureBackdropLens = isPureBackdropLens,
        accentColorInt = accentColorInt
    )
    setTag(R.id.tag_liquid_glass_opts, config)

    if (supportsRealtimeBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        setBackgroundResource(glassBackgroundRes)
        setBlurEnabled(false)
        setRenderEffect(null)

        val backdropChild = ensureBackdropChild()
        backdropChild.visibility = View.VISIBLE
        backdropChild.background = null
        backdropChild.setupWith(blurTarget)
            .setOverlayColor(overlayColor)
            .setBlurRadius(effectiveBlur)
            .setBlurAutoUpdate(true)
            .setBlurEnabled(true)
        backdropChild.setTag(R.id.tag_liquid_glass_opts, config)
        backdropChild.attachOrUpdateAgslRenderEffect()

        val borderChild = getTag(R.id.tag_liquid_glass_border_child) as? View
        if (isPureBackdropLens) {
            borderChild?.visibility = View.GONE
        } else {
            val activeBorderChild = ensureBorderOverlayChild(backdropChild)
            activeBorderChild.visibility = View.VISIBLE
            activeBorderChild.setRenderEffect(null)
            activeBorderChild.setBackgroundResource(glassBackgroundRes)
        }

        syncInternalLayerBoundsWithPadding()
        ensurePaddingSyncListener()
    } else if (supportsRealtimeBlur) {
        hideSeparatedLayers(isRobolectric = false)
        setBackgroundResource(glassBackgroundRes)
        setupWith(blurTarget)
            .setOverlayColor(overlayColor)
            .setBlurRadius(effectiveBlur)
            .setBlurAutoUpdate(true)
            .setBlurEnabled(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setRenderEffect(null)
        }
    } else {
        hideSeparatedLayers(isRobolectric = isRobolectric)
        setBackgroundResource(fallbackBackgroundRes)
        if (!isRobolectric) {
            setBlurEnabled(false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRenderEffect(null)
            }
        }
    }

    invalidate()
    return this
}

fun BlurView.updateLiquidGlassOptics(
    optics: LiquidGlassOptics = PreAlertPreferences.getLiquidGlassOptics(context),
    enabled: Boolean = PreAlertPreferences.isLiquidGlassEnabled(context),
    @Suppress("UNUSED_PARAMETER") useDynamicCornerOutline: Boolean = false,
    isPureBackdropLens: Boolean = false,
    accentColorInt: Int = ContextCompat.getColor(context, R.color.accent_cyan)
) {
    val isRobolectric = "robolectric".equals(Build.FINGERPRINT, ignoreCase = true)

    // Keep container shape completely fixed to its XML drawable outline
    outlineProvider = ViewOutlineProvider.BACKGROUND
    clipToOutline = true

    val prev = getTag(R.id.tag_liquid_glass_opts) as? LiquidGlassRenderConfig
    val config = LiquidGlassRenderConfig(
        optics = optics,
        glassBackgroundRes = prev?.glassBackgroundRes ?: R.drawable.glass_pill,
        fallbackBackgroundRes = prev?.fallbackBackgroundRes ?: R.drawable.glass_pill_fallback,
        overlayColor = prev?.overlayColor ?: Color.TRANSPARENT,
        isPureBackdropLens = isPureBackdropLens,
        accentColorInt = accentColorInt
    )
    setTag(R.id.tag_liquid_glass_opts, config)

    if (!enabled || isRobolectric) {
        hideSeparatedLayers(isRobolectric = isRobolectric)
        if (!isRobolectric) {
            setBlurEnabled(false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRenderEffect(null)
            }
        }
        invalidate()
        return
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        setRenderEffect(null)
        val backdropChild = getTag(R.id.tag_liquid_glass_backdrop_child) as? BlurView
        if (backdropChild != null) {
            backdropChild.visibility = View.VISIBLE
            backdropChild.setTag(R.id.tag_liquid_glass_opts, config)
            backdropChild.setBlurRadius(optics.blurIntensityDp.coerceAtLeast(1f))
            backdropChild.attachOrUpdateAgslRenderEffect()

            val borderChild = getTag(R.id.tag_liquid_glass_border_child) as? View
            if (isPureBackdropLens) {
                borderChild?.visibility = View.GONE
            } else if (borderChild != null) {
                borderChild.visibility = View.VISIBLE
                borderChild.setRenderEffect(null)
            }
            syncInternalLayerBoundsWithPadding()
        }
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        setBlurRadius(optics.blurIntensityDp.coerceAtLeast(1f))
        setRenderEffect(null)
    }
    invalidate()
}

fun BlurView.updateLiquidGlassState(
    @DrawableRes glassBackgroundRes: Int = R.drawable.glass_pill,
    @DrawableRes fallbackBackgroundRes: Int = R.drawable.glass_pill_fallback,
    overlayColor: Int = Color.TRANSPARENT,
    enabled: Boolean = PreAlertPreferences.isLiquidGlassEnabled(context)
) {
    val prev = getTag(R.id.tag_liquid_glass_opts) as? LiquidGlassRenderConfig
    if (prev != null) {
        val updated = prev.copy(
            glassBackgroundRes = glassBackgroundRes,
            fallbackBackgroundRes = fallbackBackgroundRes,
            overlayColor = overlayColor
        )
        setTag(R.id.tag_liquid_glass_opts, updated)
        (getTag(R.id.tag_liquid_glass_backdrop_child) as? View)
            ?.setTag(R.id.tag_liquid_glass_opts, updated)
    }

    val isRobolectric = "robolectric".equals(Build.FINGERPRINT, ignoreCase = true)
    val supportsRealtimeBlur = enabled &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        !isRobolectric

    if (supportsRealtimeBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        setBackgroundResource(glassBackgroundRes)
        setOverlayColor(Color.TRANSPARENT)
        val backdropChild = getTag(R.id.tag_liquid_glass_backdrop_child) as? BlurView
        val borderChild = getTag(R.id.tag_liquid_glass_border_child) as? View
        backdropChild?.setOverlayColor(overlayColor)
        if (borderChild != null && borderChild.visibility == View.VISIBLE) {
            borderChild.setBackgroundResource(glassBackgroundRes)
        }
    } else if (supportsRealtimeBlur) {
        setBackgroundResource(glassBackgroundRes)
        setOverlayColor(overlayColor)
    } else {
        hideSeparatedLayers(isRobolectric = isRobolectric)
        setBackgroundResource(fallbackBackgroundRes)
    }
}

private fun BlurView.ensureBackdropChild(): BlurView {
    val existing = getTag(R.id.tag_liquid_glass_backdrop_child) as? BlurView
    if (existing != null) {
        if (existing.parent !== this) {
            (existing.parent as? ViewGroup)?.removeView(existing)
            addView(existing, 0, createMatchParentLayoutParams())
        } else if (indexOfChild(existing) != 0) {
            removeView(existing)
            addView(existing, 0)
        }
        return existing
    }

    val backdrop = BlurView(context).apply {
        background = null
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    setTag(R.id.tag_liquid_glass_backdrop_child, backdrop)
    addView(backdrop, 0, createMatchParentLayoutParams())
    return backdrop
}

private fun BlurView.ensureBorderOverlayChild(backdropChild: BlurView): View {
    val targetIndex = (indexOfChild(backdropChild) + 1).coerceAtLeast(1)
    val existing = getTag(R.id.tag_liquid_glass_border_child) as? View
    if (existing != null) {
        if (existing.parent !== this) {
            (existing.parent as? ViewGroup)?.removeView(existing)
            addView(existing, targetIndex.coerceAtMost(childCount), createMatchParentLayoutParams())
        } else if (indexOfChild(existing) != targetIndex) {
            removeView(existing)
            addView(existing, targetIndex.coerceAtMost(childCount))
        }
        return existing
    }

    val borderView = View(context).apply {
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    setTag(R.id.tag_liquid_glass_border_child, borderView)
    addView(borderView, targetIndex.coerceAtMost(childCount), createMatchParentLayoutParams())
    return borderView
}

private fun BlurView.hideSeparatedLayers(isRobolectric: Boolean) {
    val backdrop = getTag(R.id.tag_liquid_glass_backdrop_child) as? BlurView
    backdrop?.let {
        it.visibility = View.GONE
        if (!isRobolectric) {
            it.setBlurEnabled(false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                it.setRenderEffect(null)
            }
        }
    }
    val border = getTag(R.id.tag_liquid_glass_border_child) as? View
    border?.let {
        it.visibility = View.GONE
        if (!isRobolectric && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            it.setRenderEffect(null)
        }
    }
}

private fun createMatchParentLayoutParams(): FrameLayout.LayoutParams {
    return FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
    )
}

private fun BlurView.ensurePaddingSyncListener() {
    val existing = getTag(R.id.tag_liquid_glass_outer_padding_listener) as? View.OnLayoutChangeListener
    if (existing == null) {
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncInternalLayerBoundsWithPadding()
        }
        setTag(R.id.tag_liquid_glass_outer_padding_listener, listener)
        addOnLayoutChangeListener(listener)
    }
}

private fun BlurView.syncInternalLayerBoundsWithPadding() {
    val targetLeft = -paddingLeft
    val targetTop = -paddingTop
    val targetRight = -paddingRight
    val targetBottom = -paddingBottom

    if (paddingLeft != 0 || paddingTop != 0 || paddingRight != 0 || paddingBottom != 0) {
        if (clipToPadding) {
            clipToPadding = false
        }
    }

    fun applyMargins(child: View?) {
        if (child == null || child.visibility != View.VISIBLE) return
        val lp = (child.layoutParams as? FrameLayout.LayoutParams) ?: createMatchParentLayoutParams()
        if (lp.leftMargin != targetLeft ||
            lp.topMargin != targetTop ||
            lp.rightMargin != targetRight ||
            lp.bottomMargin != targetBottom
        ) {
            lp.setMargins(targetLeft, targetTop, targetRight, targetBottom)
            child.layoutParams = lp
        }
    }

    applyMargins(getTag(R.id.tag_liquid_glass_backdrop_child) as? View)
    applyMargins(getTag(R.id.tag_liquid_glass_border_child) as? View)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun BlurView.attachOrUpdateAgslRenderEffect() {
    val existingListener = getTag(R.id.tag_liquid_glass_layout_listener) as? View.OnLayoutChangeListener
    if (existingListener == null) {
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                applyAgslUniformsAndEffect()
            }
        }
        setTag(R.id.tag_liquid_glass_layout_listener, listener)
        addOnLayoutChangeListener(listener)
    }
    applyAgslUniformsAndEffect()
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun BlurView.applyAgslUniformsAndEffect() {
    val w = width
    val h = height
    if (w <= 1 || h <= 1) return

    val config = getTag(R.id.tag_liquid_glass_opts) as? LiquidGlassRenderConfig
        ?: LiquidGlassRenderConfig(
            optics = PreAlertPreferences.getLiquidGlassOptics(context),
            glassBackgroundRes = R.drawable.glass_pill,
            fallbackBackgroundRes = R.drawable.glass_pill_fallback,
            overlayColor = Color.TRANSPARENT,
            isPureBackdropLens = false,
            accentColorInt = ContextCompat.getColor(context, R.color.accent_cyan)
        )
    val optics = config.optics

    val shader = (getTag(R.id.tag_liquid_glass_shader) as? RuntimeShader)
        ?: RuntimeShader(PINWAKE_LIQUID_GLASS_AGSL).also {
            setTag(R.id.tag_liquid_glass_shader, it)
        }

    val density = resources.displayMetrics.density
    val cornerPx = (optics.cornerRadiusDp * density)
        .coerceIn(1f, min(w, h) * 0.5f)

    shader.setFloatUniform("uResolution", w.toFloat(), h.toFloat())
    shader.setFloatUniform("uGlassCenter", w * 0.5f, h * 0.5f)
    shader.setFloatUniform("uGlassHalfSize", w * 0.5f, h * 0.5f)
    shader.setFloatUniform("uCornerRadius", cornerPx)
    shader.setFloatUniform("uRefraction", optics.refraction)
    shader.setFloatUniform("uEdgeFalloff", optics.edgeFalloff)
    shader.setFloatUniform("uLensZoom", optics.lensZoom)
    shader.setFloatUniform("uRefractionCurve", optics.refractionCurve)
    shader.setFloatUniform("uDispersion", optics.dispersion)
    shader.setFloatUniform("uSpecularRim", optics.specularRim)
    shader.setFloatUniform("uTintScrim", optics.tintScrim)
    shader.setFloatUniform("uAccentGlow", optics.accentGlow)
    shader.setFloatUniform(
        "uAccentColor",
        Color.red(config.accentColorInt) / 255f,
        Color.green(config.accentColorInt) / 255f,
        Color.blue(config.accentColorInt) / 255f,
        1f
    )

    setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "uBackground"))
}
