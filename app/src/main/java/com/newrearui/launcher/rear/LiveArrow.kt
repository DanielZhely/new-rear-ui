package com.newrearui.launcher.rear

/**
 * A live activity's arrow — a navigation's next turn — as a piece of glass, and one arrow turning
 * into the next (the owner, 2026-11-12: "redraw them out of glass ... morph from one type of
 * chevron to another when it is changing like we do for clocks").
 *
 * The app sends the arrow as a picture in one flat colour. Its outline is measured into a
 * distance field (SdfText), which is what the glass is drawn from; and between two arrows the
 * field is the one run to the other, so the form melts from the first into the second whatever
 * the two are — nothing here knows any app's set of arrows.
 */
object LiveArrow {
    /**
     * The arrow's own room in its field, a side; the field's, with the spread all round. BIGGER
     * THAN THE PICTURE THE APP SENDS (156 a side, and shrunk by the system at that): the picture
     * is traced into an outline first ([outline]) and the field measured from the outline drawn
     * at this size, so its edge is as sharp as the size it is shown at, not the size it came at
     * (the owner, 2026-11-12: "changing the arrows to vectors").
     */
    const val INNER = 256
    const val SPREAD = 22f
    val SIZE = INNER + 2 * SPREAD.toInt()

    /** How long one arrow takes to become the next, and in how many drawn steps. */
    const val MORPH_MS = 560f
    const val STEPS = 14

    /**
     * THE OUTLINE OF WHAT A PICTURE COVERS: every closed line round it and round each hole in
     * it, as x, y, x, y… in the picture's own pixels (a pixel's middle at its whole number).
     * Marching squares, with each crossing put where the coverage passes a half between two
     * pixels — so a soft edge gives a line finer than the pixels it was drawn in.
     */
    fun outline(coverage: FloatArray, w: Int, h: Int): List<FloatArray> {
        // A ring of nothing all round, so every line closes.
        val gw = w + 2; val gh = h + 2
        fun at(x: Int, y: Int): Float = if (x in 1..w && y in 1..h) coverage[(y - 1) * w + (x - 1)] else 0f
        // A crossing is on an edge between two pixels: 2 * cell for the edge going right, + 1 for the one going down.
        fun right(x: Int, y: Int) = 2 * (y * gw + x)
        fun down(x: Int, y: Int) = 2 * (y * gw + x) + 1
        val next = HashMap<Int, IntArray>()
        fun join(a: Int, b: Int) {
            fun put(k: Int, v: Int) { val n = next.getOrPut(k) { intArrayOf(-1, -1) }; if (n[0] < 0) n[0] = v else n[1] = v }
            put(a, b); put(b, a)
        }
        for (y in 0 until gh - 1) for (x in 0 until gw - 1) {
            val code = (if (at(x, y) >= 0.5f) 8 else 0) or (if (at(x + 1, y) >= 0.5f) 4 else 0) or
                (if (at(x + 1, y + 1) >= 0.5f) 2 else 0) or (if (at(x, y + 1) >= 0.5f) 1 else 0)
            val t = right(x, y); val b = right(x, y + 1); val l = down(x, y); val r = down(x + 1, y)
            when (code) {
                1, 14 -> join(l, b)
                2, 13 -> join(b, r)
                3, 12 -> join(l, r)
                4, 11 -> join(t, r)
                6, 9 -> join(t, b)
                7, 8 -> join(t, l)
                5 -> { join(t, l); join(b, r) }
                10 -> { join(t, r); join(l, b) }
            }
        }
        fun cross(a: Float, b: Float): Float = if (a == b) 0.5f else ((0.5f - a) / (b - a)).coerceIn(0f, 1f)
        fun pointX(id: Int): Float { val c = id / 2; val x = c % gw; val y = c / gw; return if (id % 2 == 0) x + cross(at(x, y), at(x + 1, y)) - 1f else x - 1f }
        fun pointY(id: Int): Float { val c = id / 2; val x = c % gw; val y = c / gw; return if (id % 2 == 0) y - 1f else y + cross(at(x, y), at(x, y + 1)) - 1f }
        val seen = HashSet<Int>()
        val out = ArrayList<FloatArray>()
        for (start in next.keys.sorted()) {
            if (start in seen) continue
            val ids = ArrayList<Int>()
            var prev = -1; var cur = start
            while (cur >= 0 && seen.add(cur)) {
                ids.add(cur)
                val n = next[cur] ?: break
                val go = if (n[0] != prev && n[0] !in seen) n[0] else if (n[1] != prev && n[1] !in seen) n[1] else -1
                prev = cur; cur = go
            }
            if (ids.size >= 3) out.add(FloatArray(ids.size * 2) { if (it % 2 == 0) pointX(ids[it / 2]) else pointY(ids[it / 2]) })
        }
        return out
    }

    /** Which arrow a field is: by what it covers, so the same arrow sent again is not a new one. */
    fun shape(coverage: FloatArray): Int {
        var h = 17
        for (c in coverage) h = h * 31 + if (c >= 0.5f) 1 else 0
        return h
    }

    /** [a] run to [b], [t] of the way: the form between the two. */
    fun between(a: FloatArray, b: FloatArray, t: Float): FloatArray {
        val u = t.coerceIn(0f, 1f)
        return FloatArray(a.size) { a[it] * (1f - u) + b[it] * u }
    }

    /** Which of the [STEPS] drawn steps [elapsedMs] into a change is: eased in and out; [STEPS] when it is over. */
    fun step(elapsedMs: Float): Int {
        val t = (elapsedMs / MORPH_MS).coerceIn(0f, 1f)
        val e = t * t * (3f - 2f * t)
        return Math.round(e * STEPS)
    }
}
