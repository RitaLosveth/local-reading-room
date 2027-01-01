package com.rita.pdftool;

import android.graphics.Color;
import android.graphics.Shader;
import android.os.Build;

/**
 * Android 13+ (API 33+) 原生 AGSL GPU 液态玻璃着色器，背景折射见 LiveGlass。
 *
 * <p>严格遵守 minSdk 24 守卫：不导入 API > 24 的类，仅在 {@code Build.VERSION.SDK_INT >= 33/31}
 * 分支内按全限定名延迟加载；任何机型或驱动编译异常都会静默回退到 {@link LiquidGlass} 的
 * Canvas 晶透绘制路径，不崩溃、不留白块。
 */
final class LiquidGlassShader {
    private LiquidGlassShader() { }

    /**
     * 圆角液态玻璃表面 AGSL 着色器（纤薄水晶光学模型）：
     * <ul>
     *   <li>内部保持均匀清澈、无断层的柔和晶透渐变，彻底避免宽雾带产生的“内嵌方框”伪影；</li>
     *   <li>仅在贴近圆角外缘 1.5–4dp 的极薄弯月面区施加锐利天光高光、细腻微色散与右下回弹光；</li>
     *   <li>触摸时在落点产生柔和焦散微光，静止时零开销。</li>
     * </ul>
     */
    private static final String SURFACE_AGSL =
            "uniform float2 uSize;\n"
            + "uniform float uRadius;\n"
            + "uniform float uRimWidth;\n"
            + "uniform float4 uTintTop;\n"
            + "uniform float4 uTintBottom;\n"
            + "uniform float4 uAccent;\n"
            + "uniform float2 uHotspot;\n"
            + "uniform float uHotspotStrength;\n"
            + "uniform float uDark;\n"
            + "uniform float uRefraction;\n"
            + "float sdRoundRect(float2 p, float2 b, float r) {\n"
            + "    float2 q = abs(p) - b + float2(r);\n"
            + "    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;\n"
            + "}\n"
            + "half4 main(float2 fragCoord) {\n"
            + "    float2 halfSize = max(uSize * 0.5, float2(1.0));\n"
            + "    float r = min(uRadius, min(halfSize.x, halfSize.y));\n"
            + "    float2 p = fragCoord - halfSize;\n"
            + "    float d = sdRoundRect(p, halfSize, r);\n"
            + "    float aa = clamp(1.0 - smoothstep(-0.75, 0.75, d), 0.0, 1.0);\n"
            + "    if (aa <= 0.001) return half4(0.0);\n"
            + "    float2 uv = fragCoord / max(uSize, float2(1.0));\n"
            + "    float edgePx = max(-d, 0.0);\n"
            + "    float rimBand = max(uRimWidth, 3.0);\n"
            + "    float rim = exp(-edgePx / (rimBand * 0.42));\n"
            + "    float2 eps = float2(1.0, 0.0);\n"
            + "    float2 grad = float2(\n"
            + "        sdRoundRect(p + eps.xy, halfSize, r) - sdRoundRect(p - eps.xy, halfSize, r),\n"
            + "        sdRoundRect(p + eps.yx, halfSize, r) - sdRoundRect(p - eps.yx, halfSize, r)\n"
            + "    );\n"
            + "    float2 n2 = grad / max(length(grad), 0.0001);\n"
            + "    float topLight = clamp(-n2.y * 0.75 - n2.x * 0.32 + 0.35, 0.0, 1.0);\n"
            + "    float bottomBounce = clamp(n2.y * 0.72 + n2.x * 0.25 + 0.12, 0.0, 1.0);\n"
            + "    float4 base = mix(uTintTop, uTintBottom, smoothstep(0.0, 1.0, uv.y));\n"
            + "    float3 specColor = float3(1.0) * (rim * topLight * mix(0.32, 0.20, uDark) * uRefraction);\n"
            + "    float3 dispersion = float3(\n"
            + "        max(0.0, -n2.x) * 0.10,\n"
            + "        0.02,\n"
            + "        max(0.0, n2.x) * 0.12 + max(0.0, -n2.y) * 0.06\n"
            + "    ) * rim * uRefraction;\n"
            + "    float3 bounceColor = mix(float3(0.95, 0.98, 1.0), uAccent.rgb, 0.45) * (rim * bottomBounce * mix(0.14, 0.16, uDark));\n"
            + "    float distHot = length(fragCoord - uHotspot) / max(min(uSize.x, uSize.y) * 0.85, 24.0);\n"
            + "    float caustic = exp(-distHot * distHot * 2.6) * uHotspotStrength;\n"
            + "    float3 causticRgb = mix(float3(1.0), uAccent.rgb, 0.25) * caustic * mix(0.24, 0.20, uDark);\n"
            + "    float hairline = 1.0 - smoothstep(0.0, 2.2, edgePx);\n"
            + "    float3 edgeColor = mix(float3(1.0, 1.0, 1.0), mix(float3(0.86, 0.93, 1.0), uAccent.rgb, 0.22), uDark);\n"
            + "    float edgeStrength = hairline * (mix(0.45, 0.22, uDark) + mix(0.50, 0.34, uDark) * topLight);\n"
            + "    float3 rgb = clamp(base.rgb + specColor + dispersion + bounceColor + causticRgb + edgeColor * edgeStrength, 0.0, 1.0);\n"
            + "    float alpha = clamp(base.a + hairline * mix(0.28, 0.24, uDark) + rim * 0.06 + caustic * 0.08, 0.0, 0.96) * aa;\n"
            + "    return half4(rgb * alpha, alpha);\n"
            + "}\n";

    private static volatile boolean surfaceFailed;

    static boolean supported() {
        return Build.VERSION.SDK_INT >= 33 && !surfaceFailed;
    }

    /**
     * 为指定尺寸与光学参数创建或更新一个 GPU AGSL 液态玻璃表面 Shader。
     * API < 33 或编译失败时返回 null，由调用方优雅回退到 Canvas 渲染。
     */
    static Shader surfaceShader(Object existing, float w, float h, float radiusPx, float rimWidthPx,
                                int tintTop, int tintBottom, int accent,
                                float hotX, float hotY, float hotStrength,
                                boolean dark, float refraction) {
        if (Build.VERSION.SDK_INT < 33 || surfaceFailed || w <= 1f || h <= 1f) return null;
        try {
            // api-guard: 33
            android.graphics.RuntimeShader shader = existing instanceof android.graphics.RuntimeShader
                    ? (android.graphics.RuntimeShader) existing
                    : new android.graphics.RuntimeShader(SURFACE_AGSL);
            // api-guard: 33
            shader.setFloatUniform("uSize", w, h);
            shader.setFloatUniform("uRadius", Math.max(0f, radiusPx));
            shader.setFloatUniform("uRimWidth", Math.max(4f, rimWidthPx));
            setColorUniform(shader, "uTintTop", tintTop);
            setColorUniform(shader, "uTintBottom", tintBottom);
            setColorUniform(shader, "uAccent", accent);
            // api-guard: 33
            shader.setFloatUniform("uHotspot", hotX, hotY);
            shader.setFloatUniform("uHotspotStrength", hotStrength);
            shader.setFloatUniform("uDark", dark ? 1f : 0f);
            shader.setFloatUniform("uRefraction", refraction);
            return shader;
        } catch (Throwable t) {
            surfaceFailed = true;
            return null;
        }
    }

    private static void setColorUniform(Object shaderObj, String name, int argb) {
        if (Build.VERSION.SDK_INT < 33) return;
        // api-guard: 33
        android.graphics.RuntimeShader shader = (android.graphics.RuntimeShader) shaderObj;
        float a = Color.alpha(argb) / 255f;
        float r = Color.red(argb) / 255f;
        float g = Color.green(argb) / 255f;
        float b = Color.blue(argb) / 255f;
        // api-guard: 33
        shader.setFloatUniform(name, r, g, b, a);
    }
}
