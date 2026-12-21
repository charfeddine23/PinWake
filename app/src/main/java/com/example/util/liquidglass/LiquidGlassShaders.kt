package com.example.util.liquidglass

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * Builds Android 12+ (API 31) RenderEffect blur/vibrancy chains and Android 13+ (API 33)
 * AGSL RuntimeShader lens refraction with 7-sample spectral RGB chromatic aberration
 * and progressive top fade blur masks.
 */
object LiquidGlassShaders {

    /**
     * 7-sample spectral refraction shader (Red, Orange, Yellow, Green, Cyan, Blue, Violet)
     * with rounded-rect SDF depth gradient directed toward the surface center.
     */
    val LIQUID_LENS_AGSL = """
        uniform shader content;
        uniform float2 uResolution;
        uniform float uCornerRadius;
        uniform float uLensHeight;
        uniform float uLensAmount;
        uniform float uDepthEffect;
        uniform float uChromaticAberration;

        float sdRoundedBox(float2 p, float2 b, float r) {
            float2 q = abs(p) - b + float2(r);
            return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
        }

        half4 main(float2 fragCoord) {
            float2 halfSize = max(uResolution * 0.5, float2(1.0));
            float2 centered = fragCoord - halfSize;
            float r = min(uCornerRadius, min(halfSize.x, halfSize.y));
            float dist = sdRoundedBox(centered, halfSize, r);

            if (dist > 0.0) {
                return content.eval(fragCoord);
            }

            float innerDist = -dist;
            float band = max(uLensHeight, 1.0);
            float edgeT = clamp(1.0 - innerDist / band, 0.0, 1.0);
            float curve = edgeT * edgeT * (3.0 - 2.0 * edgeT);

            // Gradient directed toward surface center (depthEffect)
            float2 toCenter = normalize(-centered + float2(0.0001));
            float depthScale = mix(1.0, 0.55 + 0.45 * clamp(length(centered / halfSize), 0.0, 1.0), uDepthEffect);
            float2 baseOffset = toCenter * (uLensAmount * curve * depthScale);

            if (uChromaticAberration < 0.5) {
                float2 uv = clamp(fragCoord + baseOffset, float2(0.0), uResolution);
                return content.eval(uv);
            }

            // 7 spectral RGB samples: Red, Orange, Yellow, Green, Cyan, Blue, Violet
            float dispersion = 0.24;
            half4 sR = content.eval(clamp(fragCoord + baseOffset * (1.0 - 3.0 * dispersion * 0.12), float2(0.0), uResolution));
            half4 sO = content.eval(clamp(fragCoord + baseOffset * (1.0 - 2.0 * dispersion * 0.12), float2(0.0), uResolution));
            half4 sY = content.eval(clamp(fragCoord + baseOffset * (1.0 - 1.0 * dispersion * 0.12), float2(0.0), uResolution));
            half4 sG = content.eval(clamp(fragCoord + baseOffset, float2(0.0), uResolution));
            half4 sC = content.eval(clamp(fragCoord + baseOffset * (1.0 + 1.0 * dispersion * 0.12), float2(0.0), uResolution));
            half4 sB = content.eval(clamp(fragCoord + baseOffset * (1.0 + 2.0 * dispersion * 0.12), float2(0.0), uResolution));
            half4 sV = content.eval(clamp(fragCoord + baseOffset * (1.0 + 3.0 * dispersion * 0.12), float2(0.0), uResolution));

            half3 accum =
                sR.rgb * half3(1.00, 0.00, 0.00) +
                sO.rgb * half3(1.00, 0.45, 0.00) +
                sY.rgb * half3(1.00, 0.90, 0.00) +
                sG.rgb * half3(0.10, 1.00, 0.20) +
                sC.rgb * half3(0.00, 0.85, 1.00) +
                sB.rgb * half3(0.10, 0.35, 1.00) +
                sV.rgb * half3(0.65, 0.10, 1.00);

            half3 weights = half3(3.85, 3.65, 3.20);
            half alpha = (sR.a + sO.a + sY.a + sG.a + sC.a + sB.a + sV.a) / 7.0;
            return half4(accum / weights, alpha);
        }
    """.trimIndent()

    /**
     * Progressive fade mask shader for TopFadeBlur (8 EaseInOut stops starting at 0.60).
     */
    val TOP_FADE_MASK_AGSL = """
        uniform shader content;
        uniform float2 uResolution;
        uniform float uFootFadeStart;

        half4 main(float2 fragCoord) {
            half4 src = content.eval(fragCoord);
            float y = clamp(fragCoord.y / max(uResolution.y, 1.0), 0.0, 1.0);
            if (y <= uFootFadeStart) {
                return src;
            }
            float t = clamp((y - uFootFadeStart) / max(1.0 - uFootFadeStart, 0.001), 0.0, 1.0);
            float inv = -2.0 * t + 2.0;
            float eased = t < 0.5
                ? 4.0 * t * t * t
                : 1.0 - (inv * inv * inv) * 0.5;
            float fadeAlpha = clamp(1.0 - eased, 0.0, 1.0);
            return half4(src.rgb * fadeAlpha, src.a * fadeAlpha);
        }
    """.trimIndent()

    fun buildSaturationFilter(): ColorMatrixColorFilter {
        val cm = ColorMatrix().apply { setSaturation(LiquidGlassSpec.SATURATION) }
        return ColorMatrixColorFilter(cm)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    fun createSurfaceRenderEffect(
        widthPx: Float,
        heightPx: Float,
        cornerRadiusPx: Float,
        density: Float,
        snapshot: LiquidGlassConfigSnapshot,
        overrideLensHeightDp: Float? = null,
        overrideLensAmountDp: Float? = null,
        overrideChromaticAberration: Boolean? = null
    ): RenderEffect? = runCatching {
        if (!snapshot.isDynamicBlurEnabled) return@runCatching null
        val blurPx = LiquidGlassSpec.blurRadiusPx(density, snapshot.glassPerformance)
            .coerceAtLeast(1.0f)

        val blurEffect = RenderEffect.createBlurEffect(
            blurPx,
            blurPx,
            Shader.TileMode.CLAMP
        )
        val vibrancyEffect = RenderEffect.createColorFilterEffect(
            buildSaturationFilter(),
            blurEffect
        )

        if (!snapshot.glassPerformance &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            widthPx > 1f &&
            heightPx > 1f
        ) {
            val shader = RuntimeShader(LIQUID_LENS_AGSL).apply {
                setFloatUniform("uResolution", widthPx, heightPx)
                setFloatUniform("uCornerRadius", cornerRadiusPx)
                val lensHeightPx = if (overrideLensHeightDp != null) {
                    overrideLensHeightDp * density * LiquidGlassSpec.GLASS_RESOLUTION_SCALE
                } else {
                    LiquidGlassSpec.effectiveLensHeightPx(density)
                }
                val lensAmountPx = if (overrideLensAmountDp != null) {
                    overrideLensAmountDp * density * LiquidGlassSpec.GLASS_RESOLUTION_SCALE
                } else {
                    LiquidGlassSpec.effectiveLensAmountPx(density)
                }
                setFloatUniform("uLensHeight", lensHeightPx)
                setFloatUniform("uLensAmount", lensAmountPx)
                setFloatUniform("uDepthEffect", if (LiquidGlassSpec.LENS_DEPTH_EFFECT) 1f else 0f)
                val useChromatic = overrideChromaticAberration ?: LiquidGlassSpec.LENS_CHROMATIC_ABERRATION
                setFloatUniform("uChromaticAberration", if (useChromatic) 1f else 0f)
            }
            val lensEffect = RenderEffect.createRuntimeShaderEffect(shader, "content")
            RenderEffect.createChainEffect(lensEffect, vibrancyEffect)
        } else {
            vibrancyEffect
        }
    }.getOrNull()

    @RequiresApi(Build.VERSION_CODES.S)
    fun createTopFadeRenderEffect(
        widthPx: Float,
        heightPx: Float,
        density: Float
    ): RenderEffect? = runCatching {
        val blurPx = (LiquidGlassSpec.TOP_BLUR_MAX_DP * density * LiquidGlassSpec.TOP_BLUR_INPUT_SCALE)
            .coerceAtLeast(1.0f)
        val blurEffect = RenderEffect.createBlurEffect(
            blurPx,
            blurPx,
            Shader.TileMode.CLAMP
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && widthPx > 1f && heightPx > 1f) {
            val shader = RuntimeShader(TOP_FADE_MASK_AGSL).apply {
                setFloatUniform("uResolution", widthPx, heightPx)
                setFloatUniform("uFootFadeStart", LiquidGlassSpec.FOOT_FADE_START)
            }
            val fadeMask = RenderEffect.createRuntimeShaderEffect(shader, "content")
            RenderEffect.createChainEffect(fadeMask, blurEffect)
        } else {
            blurEffect
        }
    }.getOrNull()
}
