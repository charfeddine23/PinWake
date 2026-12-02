package com.example.util

import android.graphics.Color
import android.graphics.Outline
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.View
import android.view.ViewOutlineProvider
import androidx.annotation.DrawableRes
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.example.R
import eightbitlab.com.blurview.BlurTarget
import eightbitlab.com.blurview.BlurView
import kotlin.math.min

const val LIQUID_GLASS_BLUR_RADIUS = 24f

/**
 * Real-time AGSL optical glass shader for API 33+ BlurView layers.
 * Computes rounded-rectangle SDF, exponential perimeter falloff, lens magnification,
 * edge coordinate bending, RGB chromatic dispersion along the edge normal,
 * frosted tint scrim, accent glow, and directional specular rim.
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
uniform float uCenterTextSafe;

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
    if (sdf > 0.5) {
        return uBackground.eval(clamp(fragCoord, float2(0.0), maxCoord));
    }

    float minHalfDim = max(min(uGlassHalfSize.x, uGlassHalfSize.y), 1.0);
    float falloffWidth = max(minHalfDim * clamp(uEdgeFalloff, 0.05, 0.90), 1.0);
    float distFromEdge = max(-sdf, 0.0);
    float rawEdge = clamp(1.0 - (distFromEdge / falloffWidth), 0.0, 1.0);
    float edgeFactor = smoothstep(0.0, 1.0, rawEdge);

    // Guard pow() base > 0 to avoid GPU NaN in interior pixels
    float curvedEdge = (edgeFactor > 0.0001) ? pow(edgeFactor, max(uRefractionCurve, 0.1)) : 0.0;

    float2 normal = roundedBoxNormal(localPos, uGlassHalfSize, radius);
    float zoomBlend = (uCenterTextSafe > 0.5) ? smoothstep(0.0, 0.85, edgeFactor) : 1.0;
    float effectiveZoom = mix(1.0, max(uLensZoom, 0.10), zoomBlend);
    float2 magnifiedPos = uGlassCenter + (localPos / effectiveZoom);

    float refractionPx = uRefraction * curvedEdge * 38.0;
    float2 refractedPos = magnifiedPos - (normal * refractionPx);

    // Chromatic dispersion: separate RGB sampling along the outward edge normal
    float dispPx = uDispersion * curvedEdge * (12.0 + uRefraction * 24.0);
    float2 sampleR = clamp(refractedPos - (normal * dispPx), float2(0.0), maxCoord);
    float2 sampleG = clamp(refractedPos, float2(0.0), maxCoord);
    float2 sampleB = clamp(refractedPos + (normal * dispPx), float2(0.0), maxCoord);

    half r = uBackground.eval(sampleR).r;
    half g = uBackground.eval(sampleG).g;
    half b = uBackground.eval(sampleB).b;
    half a = uBackground.eval(sampleG).a;
    half4 glassColor = half4(r, g, b, a);

    // Soft glass tint scrim, perimeter accent glow, and top-left specular rim highlight
    glassColor.rgb = mix(glassColor.rgb, half3(0.95, 0.98, 1.0), half(clamp(uTintScrim, 0.0, 0.55)));

    float glowMask = (edgeFactor > 0.0001) ? pow(edgeFactor, 1.45) : 0.0;
    glassColor.rgb += half3(uAccentColor.rgb) * half(uAccentGlow * 0.24 * glowMask);

    float rimMask = smoothstep(3.2, 0.0, distFromEdge);
    float directional = clamp(0.60 - 0.40 * dot(normal, normalize(float2(0.65, 0.75))), 0.20, 1.0);
    glassColor.rgb += half3(1.0) * half(uSpecularRim * rimMask * directional * 0.60);

    float aa = smoothstep(0.5, -1.0, sdf);
    return half4(glassColor.rgb, glassColor.a * half(aa));
}
"""

private data class LiquidGlassRenderConfig(
    val optics: LiquidGlassOptics,
    val useDynamicCornerOutline: Boolean,
    val isPureBackdropLens: Boolean,
    val accentColorInt: Int
)

/**
 * Configures real-time backdrop Liquid Glass on any [BlurView].
 *
 * - API 33+ with Liquid Glass enabled: RenderEffect backdrop blur via [blurTarget] + real-time AGSL
 *   [RuntimeShader] optical refraction, lens magnification, perimeter curve, and chromatic dispersion.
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
    useDynamicCornerOutline: Boolean = false,
    isPureBackdropLens: Boolean = false,
    optics: LiquidGlassOptics = PreAlertPreferences.getLiquidGlassOptics(context),
    accentColorInt: Int = ContextCompat.getColor(context, R.color.accent_cyan)
): BlurView {
    val effectiveBlur = if (blurRadius == LIQUID_GLASS_BLUR_RADIUS) {
        optics.blurIntensityDp
    } else {
        blurRadius
    }.coerceAtLeast(1f)

    if (useDynamicCornerOutline) {
        val cornerPx = optics.cornerRadiusDp * resources.displayMetrics.density
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val maxR = min(view.width, view.height) / 2f
                outline.setRoundRect(0, 0, view.width, view.height, cornerPx.coerceAtMost(maxR))
            }
        }
    } else {
        outlineProvider = ViewOutlineProvider.BACKGROUND
    }
    clipToOutline = true

    val isRobolectric = "robolectric".equals(Build.FINGERPRINT, ignoreCase = true)
    val supportsRealtimeBlur = enabled &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        !isRobolectric

    val config = LiquidGlassRenderConfig(
        optics = optics,
        useDynamicCornerOutline = useDynamicCornerOutline,
        isPureBackdropLens = isPureBackdropLens,
        accentColorInt = accentColorInt
    )
    setTag(R.id.tag_liquid_glass_opts, config)

    if (supportsRealtimeBlur) {
        setBackgroundResource(glassBackgroundRes)
        setupWith(blurTarget)
            .setOverlayColor(overlayColor)
            .setBlurRadius(effectiveBlur)
            .setBlurAutoUpdate(true)
            .setBlurEnabled(true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            attachOrUpdateAgslRenderEffect()
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setRenderEffect(null)
        }
    } else {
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
    useDynamicCornerOutline: Boolean = false,
    isPureBackdropLens: Boolean = false,
    accentColorInt: Int = ContextCompat.getColor(context, R.color.accent_cyan)
) {
    val isRobolectric = "robolectric".equals(Build.FINGERPRINT, ignoreCase = true)
    if (useDynamicCornerOutline) {
        val cornerPx = optics.cornerRadiusDp * resources.displayMetrics.density
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val maxR = min(view.width, view.height) / 2f
                outline.setRoundRect(0, 0, view.width, view.height, cornerPx.coerceAtMost(maxR))
            }
        }
    }
    clipToOutline = true

    val config = LiquidGlassRenderConfig(
        optics = optics,
        useDynamicCornerOutline = useDynamicCornerOutline,
        isPureBackdropLens = isPureBackdropLens,
        accentColorInt = accentColorInt
    )
    setTag(R.id.tag_liquid_glass_opts, config)

    if (!enabled || isRobolectric) {
        if (!isRobolectric && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setRenderEffect(null)
        }
        invalidate()
        return
    }

    if (!isRobolectric && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        setBlurRadius(optics.blurIntensityDp.coerceAtLeast(1f))
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        attachOrUpdateAgslRenderEffect()
    }
    invalidate()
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
            useDynamicCornerOutline = false,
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
    shader.setFloatUniform("uCenterTextSafe", if (config.isPureBackdropLens) 0f else 1f)

    setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "uBackground"))
}
