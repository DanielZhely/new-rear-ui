package com.newrearui.launcher.rear

import android.graphics.Paint
import android.graphics.RuntimeShader

/**
 * A live activity's ground: a soft, slowly moving gradient of the app's own colour, with grain
 * (the owner, 2026-11-11, after the web's "grainient" backgrounds). Four tones of the colour,
 * from nearly black to its light, lie in bands across the card at a slant; the bands are bent by
 * a smooth noise that drifts, so they flow like silk rather than stand as stripes; and a fine
 * grain is laid over it, strongest in the mid tones. Dark enough everywhere for white words.
 *
 * An AGSL shader on a paint (its uniforms change every frame, which a paint takes and a
 * RenderEffect would not — GlassPainter.lensFor). Written here from the idea, not from the web
 * component's code.
 */
object LiveGround {
    private const val SOURCE = """
        uniform float2 res;
        uniform float time;
        uniform float seed;
        uniform float light;
        layout(color) uniform half4 tint;

        float hash(float2 p) {
            p = fract(p * float2(123.34, 456.21));
            p += dot(p, p + 45.32);
            return fract(p.x * p.y);
        }

        // the grain's own scatter: no pattern along either side of the card. The bands' hash, asked
        // at every pixel and moved on each tick, came out in upright lines that ran across the
        // card like an old television's (the owner, 2026-11-11).
        float scatter(float2 p, float t) {
            float3 p3 = fract(float3(p.x, p.y, p.x) * float3(0.1031, 0.1030, 0.0973) + t);
            p3 += dot(p3, p3.yzx + 33.33);
            return fract((p3.x + p3.y) * p3.z);
        }

        // smooth value noise
        float noise(float2 p) {
            float2 i = floor(p);
            float2 f = fract(p);
            float2 u = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
            float a = hash(i);
            float b = hash(i + float2(1.0, 0.0));
            float c = hash(i + float2(0.0, 1.0));
            float d = hash(i + float2(1.0, 1.0));
            return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
        }

        half4 main(float2 xy) {
            float2 uv = (xy - 0.5 * res) / res.y;
            // the bands' field, bent by two layers of drifting noise, the second fed by the first
            float2 q = uv * 1.15 + float2(seed, seed * 0.37);
            float n1 = noise(q * 1.3 + float2(time * 0.05, -time * 0.035));
            float n2 = noise(q * 2.1 + float2(n1 * 1.8 - time * 0.04, n1 * 1.3 + time * 0.03));
            float2 w = uv + (float2(n1, n2) - 0.5) * 0.85;
            // across the card at a slant
            float f = dot(w, float2(0.574, 0.819)) * 0.9 + 0.5;
            f = clamp(f, 0.0, 1.0);

            float3 c = float3(tint.rgb);
            float lightAmount = clamp(light, 0.0, 1.0);
            float3 c0 = mix(c * 0.05, float3(0.80, 0.83, 0.88), lightAmount);
            float3 c1 = mix(c * 0.20, float3(0.89, 0.91, 0.95), lightAmount);
            float3 c2 = mix(c * 0.46, float3(0.95, 0.96, 0.98), lightAmount);
            float3 c3 = mix(mix(c, float3(1.0), 0.18) * 0.66, float3(1.00, 1.00, 1.00), lightAmount);
            float3 col = mix(c3, c2, smoothstep(0.0, 0.34, f));
            col = mix(col, c1, smoothstep(0.26, 0.66, f));
            col = mix(col, c0, smoothstep(0.58, 1.0, f));

            // a sheen where the field turns: silk, faintly
            float sheen = (noise(q * 2.1 + 7.0 + n2) - 0.5) * mix(0.10, 0.06, lightAmount);
            col += sheen * mix(c, float3(1.0), lightAmount);

            // grain: finest in the mid tones, shifting a couple of dozen times a second
            float lum = dot(col, float3(0.299, 0.587, 0.114));
            float g = scatter(xy, fract(floor(time * 24.0) * 0.6180339)) - 0.5;
            col += g * 0.07 * (0.35 + 1.3 * lum * (1.0 - lum) * 4.0 * 0.5);

            return half4(half3(clamp(col, 0.0, 1.0)), 1.0);
        }
    """

    private fun fract(v: Float) = v - kotlin.math.floor(v)

    private fun hash(x: Float, y: Float): Float {
        var px = fract(x * 123.34f)
        var py = fract(y * 456.21f)
        val d = px * (px + 45.32f) + py * (py + 45.32f)
        px += d; py += d
        return fract(px * py)
    }

    private fun noise(x: Float, y: Float): Float {
        val ix = kotlin.math.floor(x); val iy = kotlin.math.floor(y)
        val fx = x - ix; val fy = y - iy
        val ux = fx * fx * fx * (fx * (fx * 6f - 15f) + 10f)
        val uy = fy * fy * fy * (fy * (fy * 6f - 15f) + 10f)
        val a = hash(ix, iy); val b = hash(ix + 1f, iy)
        val c = hash(ix, iy + 1f); val d = hash(ix + 1f, iy + 1f)
        return (a + (b - a) * ux) + ((c + (d - c) * ux) - (a + (b - a) * ux)) * uy
    }

    private fun step(e0: Float, e1: Float, v: Float): Float {
        val x = ((v - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    /**
     * How light the ground is at [x], [y] of a card [width] by [height] in [color], [seconds] on,
     * with [seed]: 0 black to 1 white. THE SHADER'S OWN ARITHMETIC, done here for one point (its
     * grain and sheen left out: they are small) — so that what is written on the ground can be
     * black where it is light and white where it is dark, each piece by where it stands (the
     * owner, 2026-11-11: "luminance should not be global but rather per set of text").
     */
    fun lightAt(x: Float, y: Float, width: Float, height: Float, color: Int, seconds: Float, seed: Float, light: Boolean = false): Float =
        lightAt(x, y, width, height, color, seconds, seed, if (light) 1f else 0f)

    fun lightAt(x: Float, y: Float, width: Float, height: Float, color: Int, seconds: Float, seed: Float, light: Float): Float {
        val u = (x - 0.5f * width) / height
        val v = (y - 0.5f * height) / height
        val qx = u * 1.15f + seed
        val qy = v * 1.15f + seed * 0.37f
        val n1 = noise(qx * 1.3f + seconds * 0.05f, qy * 1.3f - seconds * 0.035f)
        val n2 = noise(qx * 2.1f + n1 * 1.8f - seconds * 0.04f, qy * 2.1f + n1 * 1.3f + seconds * 0.03f)
        val wx = u + (n1 - 0.5f) * 0.85f
        val wy = v + (n2 - 0.5f) * 0.85f
        val f = ((wx * 0.574f + wy * 0.819f) * 0.9f + 0.5f).coerceIn(0f, 1f)
        val lum = (0.299f * (color shr 16 and 0xFF) + 0.587f * (color shr 8 and 0xFF) + 0.114f * (color and 0xFF)) / 255f
        // The four tones' lightness, as the shader mixes them.
        val lightAmount = light.coerceIn(0f, 1f)
        val l0 = lum * 0.05f + (0.82f - lum * 0.05f) * lightAmount
        val l1 = lum * 0.20f + (0.90f - lum * 0.20f) * lightAmount
        val l2 = lum * 0.46f + (0.96f - lum * 0.46f) * lightAmount
        val darkL3 = (lum + (1f - lum) * 0.18f) * 0.66f
        val l3 = darkL3 + (1f - darkL3) * lightAmount
        var l = l3 + (l2 - l3) * step(0f, 0.34f, f)
        l += (l1 - l) * step(0.26f, 0.66f, f)
        l += (l0 - l) * step(0.58f, 1f, f)
        return l.coerceIn(0f, 1f)
    }

    /**
     * MAGIC SNAP'S GROUND: the same gradient, SMOOTH (the owner, 2026-11-19 — so that it is told
     * from a live activity's at a glance). The live cards' hard-edged shapes come of how the GPU
     * rounds [SOURCE]'s hash, and are kept there on purpose; here the hash is one that rounds
     * cleanly, and the bands flow soft. [SOURCE] itself is not touched.
     */
    private val SMOOTH_SOURCE: String by lazy {
        val from = SOURCE.indexOf("float hash(float2 p) {")
        val to = SOURCE.indexOf("}", from) + 1
        SOURCE.substring(0, from) + """float hash(float2 p) {
            float3 p3 = fract(float3(p.x, p.y, p.x) * 0.1031);
            p3 += dot(p3, p3.yzx + 33.33);
            return fract((p3.x + p3.y) * p3.z);
        }""" + SOURCE.substring(to)
    }
    private val smooth: RuntimeShader? by lazy {
        try { RuntimeShader(SMOOTH_SOURCE) } catch (e: IllegalArgumentException) {
            android.util.Log.e("NewRearUiRear", "snap ground: the shader does not compile — the plain ground: ${e.message}")
            null
        }
    }
    private val smoothPaint: Paint by lazy { Paint().apply { shader = smooth } }

    /** [frame], of the smooth ground (Rear Moments's). */
    fun smoothFrame(width: Float, height: Float, color: Int, seconds: Float, seed: Float): Paint? {
        val s = smooth ?: return null
        s.setFloatUniform("res", width, height)
        s.setFloatUniform("time", seconds)
        s.setFloatUniform("seed", seed)
        s.setFloatUniform("light", 0f)
        s.setColorUniform("tint", color or (0xFF shl 24))
        return smoothPaint
    }

    /**
     * Stock wallpaper ground: 2D simplex gradient noise on a triangular lattice so long-running
     * animation has no square-grid '+' seams or GPU hash rounding ridges.
     */
    private val STOCK_SOURCE: String by lazy {
        val marker = "// smooth value noise"
        val from = SOURCE.indexOf(marker)
        val to = SOURCE.indexOf("}", SOURCE.indexOf("float noise(float2 p) {", from)) + 1
        SOURCE.substring(0, from) + """float2 grad(float2 p) {
            float2 s = p + float2(17.13, 31.71);
            float3 p3 = fract(float3(s.x, s.y, s.x) * float3(0.1031, 0.1030, 0.0973));
            p3 += dot(p3, p3.yzx + 33.33);
            float2 g = fract((p3.xx + p3.yz) * p3.zy) * 2.0 - 1.0;
            float len = length(g);
            return len > 0.0001 ? g / len : float2(1.0, 0.0);
        }

        // 2D simplex noise: triangular lattice eliminates horizontal/vertical '+' grid seams
        float noise(float2 p) {
            float k1 = 0.366025404;
            float k2 = 0.211324865;
            float2 i = floor(p + (p.x + p.y) * k1);
            float2 a = p - i + (i.x + i.y) * k2;
            float2 o = a.x > a.y ? float2(1.0, 0.0) : float2(0.0, 1.0);
            float2 b = a - o + float2(k2);
            float2 c = a - float2(1.0 - 2.0 * k2);
            float3 h = max(float3(0.5) - float3(dot(a, a), dot(b, b), dot(c, c)), float3(0.0));
            float3 h2 = h * h;
            float3 h4 = h2 * h2;
            float3 g = float3(dot(a, grad(i)), dot(b, grad(i + o)), dot(c, grad(i + float2(1.0))));
            return clamp(0.5 + 0.45 * dot(h4 * g, float3(70.0)), 0.0, 1.0);
        }""" + SOURCE.substring(to)
    }

    /** An independent [RuntimeShader] instance for the panel's Stock wallpaper backdrop. */
    fun create(): RuntimeShader? =
        try { RuntimeShader(STOCK_SOURCE) } catch (e: IllegalArgumentException) {
            android.util.Log.e("NewRearUiRear", "stock ground: the shader does not compile: ${e.message}")
            null
        }

    /** Configure a standalone [LiveGround] shader instance for [color] over [width] x [height]. */
    fun look(shader: RuntimeShader, color: Int, width: Float, height: Float, seed: Float, light: Boolean = false) =
        look(shader, color, width, height, seed, if (light) 1f else 0f)

    fun look(shader: RuntimeShader, color: Int, width: Float, height: Float, seed: Float, light: Float) {
        shader.setFloatUniform("res", width, height)
        shader.setFloatUniform("seed", seed)
        shader.setFloatUniform("light", light.coerceIn(0f, 1f))
        shader.setColorUniform("tint", color or (0xFF shl 24))
    }

    /** Luminance cells for [color] on a [side]x[side] grid for glass refraction contrast. */
    fun cells(side: Int, width: Float, height: Float, color: Int, seed: Float, light: Boolean = false): FloatArray =
        cells(side, width, height, color, seed, if (light) 1f else 0f)

    fun cells(side: Int, width: Float, height: Float, color: Int, seed: Float, light: Float): FloatArray =
        FloatArray(side * side) { idx ->
            val x = ((idx % side) + 0.5f) / side * width
            val y = ((idx / side) + 0.5f) / side * height
            lightAt(x, y, width, height, color, 0f, seed, light)
        }

    /** Null when the program does not compile: the card keeps its plain gradient. */
    private val shader: RuntimeShader? by lazy {
        try { RuntimeShader(SOURCE) } catch (e: IllegalArgumentException) {
            android.util.Log.e("NewRearUiRear", "live ground: the shader does not compile — the plain gradient: ${e.message}")
            null
        }
    }
    private val paint: Paint by lazy { Paint().apply { shader = LiveGround.shader } }

    /** The paint for one frame of a card [width] by [height], in [color], [seconds] on; [seed] its own, so two cards differ. */
    fun frame(width: Float, height: Float, color: Int, seconds: Float, seed: Float): Paint? {
        val s = shader ?: return null
        s.setFloatUniform("res", width, height)
        s.setFloatUniform("time", seconds)
        s.setFloatUniform("seed", seed)
        s.setFloatUniform("light", 0f)
        s.setColorUniform("tint", color or (0xFF shl 24))
        return paint
    }
}
