package com.newrearui.launcher.rear

import android.graphics.Paint
import android.graphics.RuntimeShader
import kotlin.math.cos
import kotlin.math.sin

/**
 * NOTIFICATIONS IN ALWAYS-ON, WITHOUT WAKING THE BACK (the owner, 2026-11-11): "instead of
 * opening the back every time I'd rather have some icons so people know they have
 * notifications". While the back is in always-on a notification no longer lights the page and
 * drops a banner over it. The apps that have something waiting stand as small icons round the
 * bottom camera, to its right, each turned to where it sits on the rim, with a little pill at
 * its bottom right saying how many when there is more than one; and the margins of the back
 * glow briefly in the app's own colour ([NoticeGlow]).
 *
 * Pure: which apps, where, how big as they arrive. RearDialView draws them.
 */
object AodBadges {

    /** One app with something waiting: how many notifications it has. */
    data class Badge(val pkg: String, val count: Int)

    /** Where a badge stands: its middle, and how far it is turned (degrees, clockwise), as the rim is there. */
    class Slot(val x: Float, val y: Float, val turn: Float)

    /** No more apps than this show. */
    const val MAX = 5
    /** An icon's side, in panel units. */
    const val ICON = 46f
    /** How far from the camera's middle the icons stand: clear of the ring round it. */
    const val RADIUS = 176f
    /**
     * The middle of the icons' run round the camera, in degrees clockwise from straight right,
     * and the step from one to the next. THEY ARE CENTRED ON THAT MIDDLE, however many (the owner,
     * 2026-11-11): one stands on it, two either side of it, three with the second on it.
     */
    const val MIDDLE = -3f
    const val STEP = 22f
    /** How long an icon takes to arrive, and to go. */
    const val SPAWN_MS = 460L
    const val LEAVE_MS = 320L

    /**
     * The apps to show for the notifications waiting, [pkgs] newest first (one entry a
     * notification): the [MAX] apps heard from most recently, THE MOST RECENT FIRST (the owner,
     * 2026-11-11: it stands at the top), each with how many it has.
     */
    fun of(pkgs: List<String>): List<Badge> {
        val counts = LinkedHashMap<String, Int>()
        // In the order each app was last heard from, the latest first.
        for (p in pkgs) if (p.isNotEmpty()) counts[p] = (counts[p] ?: 0) + 1
        return counts.entries.take(MAX).map { Badge(it.key, it.value) }
    }

    /** Where icon [i] of [count] stands in the run, in steps from its middle: the run is centred on it. */
    fun place(i: Int, count: Int): Float = i - (count - 1) / 2f

    /** What the pill says for [count] notifications: nothing for one, the number to 99, then "99+". */
    fun label(count: Int): String? = when {
        count <= 1 -> null
        count > 99 -> "99+"
        else -> count.toString()
    }

    /**
     * Where [index] steps from the run's middle ([place]; between two while an icon moves)
     * stands round a camera at [cx], [cy]; [out] of the way out from the camera's middle (1: on
     * the rim).
     */
    fun slot(index: Float, cx: Float, cy: Float, out: Float = 1f): Slot {
        val deg = MIDDLE + index * STEP
        val a = Math.toRadians(deg.toDouble())
        return Slot(cx + RADIUS * out * cos(a).toFloat(), cy + RADIUS * out * sin(a).toFloat(), deg)
    }

    /** An icon on its way in or out: how far out from the camera's middle, how big, how much there. */
    class Motion(val out: Float, val scale: Float, val alpha: Float)

    /**
     * An icon [ms] after it arrived. IT COMES OUT OF THE CAMERA (the owner, 2026-11-11: "they
     * should come from the center of the camera"): from the lens's middle out to its place on
     * the rim, a little past it and back, growing as it comes.
     */
    fun spawn(ms: Long): Motion {
        val t = (ms.toFloat() / SPAWN_MS).coerceIn(0f, 1f)
        // Out past its place and back, as something set down.
        val c = 1.70158f
        val u = t - 1f
        val back = 1f + (c + 1f) * u * u * u + c * u * u
        return Motion(out = back, scale = 0.35f + 0.65f * (1f - (1f - t) * (1f - t)), alpha = (t * 2.5f).coerceAtMost(1f))
    }

    /** An icon [ms] after its app was pushed out by a newer one, or cleared: back into the camera, shrinking, fading. */
    fun leave(ms: Long): Motion {
        val t = (ms.toFloat() / LEAVE_MS).coerceIn(0f, 1f)
        val e = t * t
        return Motion(out = 1f - e, scale = 1f - 0.6f * e, alpha = 1f - t)
    }

    /**
     * The colour an app's icon is mostly of, for its glow: its [pixels] (ARGB) weighed by how
     * vivid and how solid each is, so a white plate or a grey rim counts for little. Brought up
     * to full brightness — it is a light. White for an icon with no colour to speak of.
     */
    fun accent(pixels: IntArray): Int {
        var r = 0.0; var g = 0.0; var b = 0.0; var w = 0.0
        for (p in pixels) {
            val a = (p ushr 24) / 255.0
            if (a < 0.5) continue
            val pr = (p shr 16 and 0xFF) / 255.0; val pg = (p shr 8 and 0xFF) / 255.0; val pb = (p and 0xFF) / 255.0
            val mx = maxOf(pr, pg, pb); val mn = minOf(pr, pg, pb)
            val sat = if (mx <= 0.0) 0.0 else (mx - mn) / mx
            val weight = a * sat * sat * mx
            r += pr * weight; g += pg * weight; b += pb * weight; w += weight
        }
        if (w < pixels.size * 0.004) return 0xFFFFFFFF.toInt()
        r /= w; g /= w; b /= w
        val mx = maxOf(r, g, b).coerceAtLeast(1e-6)
        fun ch(v: Double) = (v / mx * 255.0).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
    }
}

/**
 * The margins of the back lit briefly as a notification lands in always-on: as table mode's
 * frame of light, in the colour of the app it is from, and gone in [MS]. A notification
 * landing while one still glows starts it over, the colour running from the old app's to the
 * new one's (RearDialView's colour tween).
 *
 * SOFT, AND UNEVEN (the owner, 2026-11-11: "a nicer softer animation curve", "some areas
 * brighter, some less"). It was hard, soft, hard, soft, off, the same all the way round. Now it
 * swells in gently, breathes once, and dies away slowly ([strength]); and round the frame the
 * light is brighter in some stretches than others, reaching further in there, the stretches
 * drifting as it glows — different each time (the shader's `seed`).
 */
object NoticeGlow {
    const val MS = 2_400L

    /** How lit [ms] after the notification landed: 0 to 1 — in over [RISE_MS], a breath, out over the rest. */
    fun strength(ms: Long): Float = strength(ms, ms)

    /**
     * How lit, [sinceFirst] ms after the glow began and [sinceLast] after the latest
     * notification landed in it. ONE GLOW FOR A RUN OF THEM (the owner, 2026-11-11: "they cut
     * the notification of each other"): a notification landing in a glow does not start it
     * over — it had dropped to nothing and come up again each time. The glow stays as it is,
     * only its colour runs to the new app's, and it holds for as long after the latest one as
     * it would have after the first, then dies away.
     */
    fun strength(sinceFirst: Long, sinceLast: Long): Float {
        if (sinceFirst <= 0L || sinceLast < 0L || sinceLast >= MS) return 0f
        val rise = smooth(sinceFirst / RISE_MS)
        val fall = 1f - smooth((sinceLast - FALL_FROM_MS) / (MS - FALL_FROM_MS))
        // A slow breath all the while: a little less and back, never a blink.
        val breath = 1f - BREATH * (0.5f - 0.5f * kotlin.math.cos(2.0 * Math.PI * sinceFirst / MS).toFloat())
        return (rise * fall * breath).coerceIn(0f, 1f)
    }

    private fun smooth(v: Float): Float {
        val x = v.coerceIn(0f, 1f)
        return x * x * x * (x * (x * 6f - 15f) + 10f)
    }

    private const val RISE_MS = 520f
    private const val FALL_FROM_MS = 800f
    private const val BREATH = 0.22f

    /** How far in from the edge the light reaches, in panel units. */
    private const val EDGE = 56f

    private const val SOURCE = """
        uniform float2 res;
        uniform float radius;
        uniform float edge;
        uniform float strength;
        uniform float time;
        uniform float seed;
        layout(color) uniform half4 tint;
        half4 main(float2 p) {
            // how far inside the display's own rounded rectangle
            float2 hs = res * 0.5;
            float2 q = abs(p - hs) - (hs - radius);
            float d = radius - length(max(q, float2(0.0))) - min(max(q.x, q.y), 0.0);
            // which way round the frame: the light is not the same all the way round
            float2 v = (p - hs) / hs;
            float ang = atan(v.y, v.x);
            float wave = 0.55 * sin(ang * 2.0 + time * 0.9 + seed)
                + 0.30 * sin(ang * 3.0 - time * 1.4 + seed * 1.7)
                + 0.15 * sin(ang * 7.0 + time * 2.3 + seed * 0.6);
            float bright = 0.5 + 0.5 * wave;
            // brighter stretches reach further in
            float reach = edge * (0.55 + 0.9 * bright);
            float rim = 1.0 - clamp(d / reach, 0.0, 1.0);
            rim = rim * rim * rim * (0.3 + 0.7 * bright);
            float a = clamp(rim * strength, 0.0, 1.0);
            return half4(half3(float3(tint.rgb) * a), half(a));
        }
    """

    /** Null when the program does not compile: no glow, and the panel carries on (as TableGlow). */
    private val shader: RuntimeShader? by lazy {
        try { RuntimeShader(SOURCE) } catch (e: IllegalArgumentException) {
            android.util.Log.e("NewRearUiRear", "notice glow: the shader does not compile — no glow: ${e.message}")
            null
        }
    }
    private val paint: Paint by lazy { Paint().apply { shader = NoticeGlow.shader } }

    /**
     * The paint for one frame: [color] at [strength], on a display [width] by [height] with
     * corners of [radius]; [seconds] into this glow (its brighter stretches drift), and [seed]
     * its own (where they lie).
     */
    fun frame(width: Float, height: Float, color: Int, strength: Float, radius: Float, seconds: Float, seed: Float): Paint? {
        val s = shader ?: return null
        s.setFloatUniform("time", seconds)
        s.setFloatUniform("seed", seed)
        s.setFloatUniform("res", width, height)
        s.setFloatUniform("radius", radius.coerceIn(1f, minOf(width, height) / 2f))
        s.setFloatUniform("edge", EDGE)
        s.setFloatUniform("strength", strength)
        s.setColorUniform("tint", color or (0xFF shl 24))
        return paint
    }
}
