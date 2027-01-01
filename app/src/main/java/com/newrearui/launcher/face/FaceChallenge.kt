package com.newrearui.launcher.face

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.face.Face
import kotlin.math.abs

internal enum class FaceHint(val prompt: String) {
    LOOK("Look at the camera"), CLOSER("Move a little closer"), CENTER("Center your face"),
    ALONE("One face at a time"), OPEN("Open your eyes"),
    STILL("Hold still"), LIGHT("Try brighter light"), MISMATCH("Face not recognized"), TIMEOUT("Scan timed out"),
    UNAVAILABLE("Camera unavailable"), ERROR("Couldn’t check face"),
}

/**
 * Require three spaced, consistent identity samples from one tracking sequence.
 * A natural blink simply pauses sampling. Neither motion nor eye state proves identity.
 */
internal class FaceChallenge(private val enrolled: FloatArray?) {
    private var anchor: FloatArray? = null
    private var samples = 0
    private var sampledAt = 0L
    private var liveSum = 0f
    private var liveVotes = 0
    private var darkSince = -1L
    private var lastAt = 0L
    private var track: Int? = null
    private var box: Rect? = null
    private var misses = 0
    private var firstMissAt = 0L
    private var rejectedSequences = 0

    fun reset(keepMisses: Boolean = false) {
        anchor?.fill(0f)
        anchor = null
        samples = 0
        sampledAt = 0
        liveSum = 0f
        liveVotes = 0
        lastAt = 0
        track = null
        box = null
        if (!keepMisses) {
            misses = 0
            firstMissAt = 0L
        }
    }

    fun frame(
        frame: Bitmap, faces: List<Face>, now: Long, engine: FaceEngine,
        hint: (FaceHint) -> Unit, complete: (FloatArray) -> Unit,
    ) {
        fun restart(why: FaceHint, keepMisses: Boolean = false) {
            reset(keepMisses)
            hint(why)
        }
        if (enrolled != null && faces.isEmpty() && tooDark(frame)) {
            if (darkSince < 0) darkSince = now
            if (now - darkSince >= 850) return restart(FaceHint.TIMEOUT)
        } else darkSince = -1L
        val face = faces.singleOrNull() ?: return restart(if (faces.isEmpty()) FaceHint.LOOK else FaceHint.ALONE)
        val bounds = face.boundingBox
        if (bounds.width() < 115 || bounds.height() < 115) return restart(FaceHint.CLOSER)
        if (bounds.left < 0 || bounds.top < 0 || bounds.right > frame.width || bounds.bottom > frame.height ||
            abs(face.headEulerAngleY) > 18 || abs(face.headEulerAngleX) > 20 || abs(face.headEulerAngleZ) > 22
        ) return restart(FaceHint.CENTER)
        // A long blink can outlast a sample even when tracking kept receiving frames.
        // Expire the old sequence before recording the new frame's tracking data.
        if (samples > 0 && now - sampledAt > 700) reset()
        val previous = box
        if (previous != null && (track != face.trackingId || now - lastAt !in 1..700 ||
            abs(previous.centerX() - bounds.centerX()) > bounds.width() * 0.3f ||
            abs(previous.centerY() - bounds.centerY()) > bounds.height() * 0.3f ||
            bounds.width().toFloat() / previous.width() !in 0.72f..1.4f)
        ) reset()
        track = face.trackingId
        lastAt = now
        box = Rect(bounds)
        val left = face.leftEyeOpenProbability ?: return restart(FaceHint.LOOK)
        val right = face.rightEyeOpenProbability ?: return restart(FaceHint.LOOK)
        if (!(left >= 0.55f && right >= 0.55f)) return hint(FaceHint.OPEN)
        if (samples > 0 && now - sampledAt < 90) return

        val vector = engine.vector(frame, face) ?: return restart(FaceHint.LOOK)
        try {
            if (enrolled != null && similarity(vector, enrolled) < 0.54f) {
                // Allow the lens to settle. Three blurry frames can arrive in a tenth of a second.
                if (misses++ == 0) firstMissAt = now
                val failed = misses >= 3 && now - firstMissAt >= 500
                return restart(if (failed) FaceHint.MISMATCH else FaceHint.STILL, keepMisses = true)
            }
            // A confirmed match breaks the run of misses from camera startup.
            misses = 0
            firstMissAt = 0L
            val first = anchor
            if (first != null && similarity(vector, first) < 0.60f) return restart(FaceHint.STILL)
            val live = engine.passive.score(frame, bounds)
            if (first == null) anchor = vector.copyOf()
            sampledAt = now
            samples++
            liveSum += live
            if (live > 0.5f) liveVotes++
            if (samples < 3 || first == null) return hint(FaceHint.STILL)
            if (liveVotes < 2 || liveSum / samples < 0.6f) {
                // Allow a second sequence while exposure settles. Repeated failed
                // passive checks must reach the same retry limit as identity misses.
                if (enrolled != null && ++rejectedSequences >= 2) return restart(FaceHint.MISMATCH)
                return restart(FaceHint.LIGHT)
            }
            complete(FloatArray(first.size) { first[it] + vector[it] }.normalized())
        } finally {
            vector.fill(0f)
        }
    }

    private fun tooDark(frame: Bitmap): Boolean {
        // A sparse center sample is enough for the shortcut to manual entry.
        var luminance = 0
        for (y in 2..6) for (x in 2..6) {
            val rgb = frame.getPixel(frame.width * x / 8, frame.height * y / 8)
            luminance += (rgb shr 16 and 255) + 2 * (rgb shr 8 and 255) + (rgb and 255)
        }
        return luminance < 25 * 4 * 24
    }
}
