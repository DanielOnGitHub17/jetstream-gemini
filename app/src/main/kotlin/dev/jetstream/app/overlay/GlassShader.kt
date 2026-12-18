package dev.jetstream.app.overlay

import android.graphics.Color
import android.graphics.RuntimeShader
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import dev.jetstream.app.overlay.motion.Pose
import kotlin.math.cos
import kotlin.math.sin

/**
 * The voice bar and the flower as one shader (Android 13 and later), so the capsule can melt into the
 * six lobes instead of cross-fading. The shape is a signed depth: positive inside, in pixels from the
 * edge. Light and colour are laid out in the reference's units, a flower radius of 244, so that they
 * sit in the same places at any size. Colours are 0..1, unpremultiplied until the very end.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
class GlassShader private constructor(private val shader: RuntimeShader) {
    val runtimeShader: RuntimeShader get() = shader

    fun update(cx: Float, cy: Float, halfWidth: Float, halfHeight: Float, pose: Pose, palette: Palette, density: Float) {
        shader.setFloatUniform("center", cx, cy)
        shader.setFloatUniform("halfSize", halfWidth, halfHeight)
        shader.setFloatUniform("petals", pose.petals)
        shader.setFloatUniform("angle", pose.angle)
        shader.setFloatUniform("tint", pose.tint)
        shader.setFloatUniform("resting", pose.resting)
        shader.setFloatUniform("flare", pose.flare)
        shader.setFloatUniform("drift", pose.drift)
        shader.setFloatUniform("fillLight", pose.fill)
        shader.setFloatUniform("glint", pose.glint)
        shader.setFloatUniform("axis", cos(pose.lightAngle), sin(pose.lightAngle))
        shader.setFloatUniform("dp", density)
        setColor("glass", palette.glass)
        setColor("rim", palette.rim)
    }

    private fun setColor(name: String, argb: Int) =
        shader.setFloatUniform(name, Color.red(argb) / 255f, Color.green(argb) / 255f, Color.blue(argb) / 255f, Color.alpha(argb) / 255f)

    companion object {
        private const val TAG = "JetStream"

        /** Null when the device cannot compile it; the Canvas painter then draws instead. */
        fun create(): GlassShader? = try {
            GlassShader(RuntimeShader(SOURCE)).also {
                it.shader.setFloatUniform("sky", 84f / 255f, 223f / 255f, 1f)
                it.shader.setFloatUniform("deep", 50f / 255f, 133f / 255f, 248f / 255f)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "overlay: glass shader unavailable, drawing with Canvas", e)
            null
        }

        private val SOURCE = """
            uniform float2 center;
            uniform float2 halfSize;
            uniform float petals;
            uniform float angle;
            uniform float tint;
            uniform float resting;
            uniform float flare;
            uniform float drift;
            uniform float fillLight;
            uniform float glint;
            uniform float2 axis;
            uniform float dp;
            uniform float3 sky;
            uniform float3 deep;
            uniform float4 glass;
            uniform float4 rim;

            float bell(float x) { return exp(-x * x); }
            float pool(float2 p) { return exp(-dot(p, p)); }

            // Depth inside the six-lobed outline, in units of its radius: the lobes are circles of
            // radius 0.486 set 0.514 out from the middle, and a disc fills the middle up to the valleys.
            float flowerDepth(float2 q) {
                float depth = 0.854 - length(q);
                for (int i = 0; i < 6; i++) {
                    float a = angle + float(i) * 1.0471976;
                    depth = max(depth, 0.486 - length(q - 0.514 * float2(cos(a), sin(a))));
                }
                return depth;
            }

            half4 main(float2 xy) {
                float2 p = xy - center;
                float straight = max(halfSize.x - halfSize.y, 0.0);
                float2 cap = p - float2(clamp(p.x, -straight, straight), 0.0);
                float depth = halfSize.y - length(cap);
                if (petals > 0.0) depth = mix(depth, flowerDepth(p / halfSize) * halfSize.y, petals);
                float coverage = smoothstep(-0.7, 0.7, depth);
                if (coverage <= 0.0) return half4(0.0);

                // The bar: frosted glass with a fine white rim.
                float rimBand = 1.0 - smoothstep(0.6 * dp, 1.6 * dp, depth);
                float3 clearColor = mix(glass.rgb, rim.rgb, rimBand * rim.a);
                float clearAlpha = mix(glass.a, max(glass.a, rim.a), rimBand);

                // The flower, laid out in reference units.
                float2 u = p / halfSize;
                float2 n = p / max(length(p), 0.001);
                float e = depth * 244.0 / halfSize.y;
                float high = 1.0 - smoothstep(-0.72, 0.55, u.y);
                float3 body = mix(deep, sky, 0.82 * high);
                body += (sky - deep) * 0.36 * pool((u - float2(0.29, -0.17)) / float2(0.27, 0.36));
                body += float3(0.024, 0.13 - 0.12 * high, 0.03) * smoothstep(0.1, 0.72, abs(u.x));
                body += drift * float3(0.24, 0.024, 0.024) * pool((u + float2(0.24, 0.28)) / 0.32);
                body += max(drift, flare * 0.72) * float3(0.18, -0.11, -0.016) * pool((u - float2(0.22, 0.43)) / 0.16);
                body += fillLight * float3(0.0, 0.08, 0.024) * pool(u / 0.7);

                // Milky light caught just inside the edge, deeper toward the bottom.
                float lip = bell((e - 26.0) / 27.0);
                float scatter = bell((e - 27.0) / 53.0);
                float3 milk = float3(0.929, 0.957, 1.0);
                float3 color = mix(body, milk, clamp(0.33 * lip + 0.21 * scatter - 0.025 * n.y, 0.0, 1.0));

                // The sweep: the rim lights up on the side facing the light as it passes.
                float facing = smoothstep(0.49, 0.94, dot(n, axis));
                float light = flare * (facing + 0.64 * fillLight + 0.1);
                float spark = bell((e - 25.0) / 18.0) * smoothstep(8.0, 19.0, e);
                float halo = bell((e - 43.0) / 58.0) * smoothstep(8.0, 18.0, e);
                color += light * (float3(0.27, 0.165, 0.075) * spark + float3(0.165, 0.106, 0.047) * halo);

                // Resting: the blue drains into milky frost with a glint that moves across.
                float2 glintAxis = normalize(mix(float2(-0.90, 0.44), float2(-0.89, -0.46), glint));
                float glow = smoothstep(0.54, 1.0, dot(n, glintAxis));
                float3 frost = mix(float3(0.72, 0.70, 0.733), float3(0.85, 0.796, 0.843), high);
                frost = mix(frost, mix(deep, sky, high), 0.3);
                frost = mix(frost, float3(0.929, 0.96, 1.0), 0.39 * lip + 0.16 * scatter);
                frost += float3(0.067, 0.063, 0.05) * glow * scatter;
                color = mix(color, frost, resting);

                // The outermost wall, darker at the sides, and a bright seam just inside it. Measured in
                // pixels with a floor, because at phone size the reference's widths would fall under one.
                float vertical = abs(n.y);
                float3 wall = mix(float3(0.424, 0.522, 0.733), float3(0.776, 0.816, 0.906), pow(vertical, 1.5));
                wall = mix(wall, float3(0.843, 0.867, 0.918), 0.45 * resting);
                float perUnit = halfSize.y / 244.0;
                float wallWidth = max((4.6 - 1.3 * vertical) * perUnit, 1.1 * dp);
                float seamAt = wallWidth + max(1.35 * perUnit, 0.7 * dp);
                color = mix(color, float3(0.91, 0.976, 1.0), 0.8 * bell((depth - seamAt) / max(1.9 * perUnit, 0.9 * dp)));
                color = mix(wall, color, smoothstep(wallWidth - 0.5 * dp, wallWidth + 0.5 * dp, depth));

                float alpha = mix(clearAlpha, 1.0, tint) * coverage;
                float3 rgb = mix(clearColor, color, tint);
                return half4(half3(clamp(rgb, 0.0, 1.0) * alpha), half(alpha));
            }
        """.trimIndent()
    }
}
