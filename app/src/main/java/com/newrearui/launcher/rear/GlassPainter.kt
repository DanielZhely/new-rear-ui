package com.newrearui.launcher.rear

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RecordingCanvas
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import com.newrearui.launcher.data.GlassStyle

/**
 * Panes of glass, drawn into any canvas that can hold render nodes — the panel's view, or
 * a surface's hardware canvas in the shell, which has no View, no Activity and no
 * Resources of ours. Everything a pane needs is handed in: where it is, its tint, and
 * the node it bends. Moved out of RearDialView so the portal sheet can be drawn by both.
 *
 * One per drawing surface: it holds that surface's node pool and lens cache. Call
 * [beginFrame] at the start of every frame.
 *
 * Not thread-safe; all painters in a process must draw one at a time (ShellSheet
 * serialises with its DRAW lock) — they share Glass's shaders (uniforms, highlight matrix).
 */
class GlassPainter {

    /** The root canvas's panel-space size & view scale this frame. */
    private var rootWidth = 0
    private var rootHeight = 0
    private var rootScaleX = 1f
    private var rootScaleY = 1f
    private var blurRadius = 0f
    private var curveScale = 1f
    private var dispersionScale = 1f
    private var opaqueAlpha = Math.round(GlassStyle.DEFAULT_OPAQUENESS * 255f)
    private var opaqueColor = 0xFFFFFFFF.toInt()
    private var outlineScale = 1f
    private var outlineColor = Glass.LIGHT_COLOR

    /** Applies the user's [GlassStyle] blur, curve, dispersion, opaqueness, and outline settings for this frame. */
    fun configure(style: GlassStyle?) {
        val resolved = style ?: GlassStyle.DEFAULT
        val nextBlur = resolved.blur.coerceIn(0f, 64f)
        val nextCurve = resolved.refraction.coerceIn(0f, 4f)
        val nextDispersion = resolved.dispersion.coerceIn(0f, 3f)
        val nextOutline = resolved.outline.coerceIn(0f, 2f)
        val nextOutlineColor = resolved.outlineColor
        val nextOpaqueAlpha = Math.round(resolved.opaqueness.coerceIn(0f, 1f) * 255f).coerceIn(0, 255)
        val nextOpaqueColor = resolved.opaqueColor
        if (nextBlur != blurRadius || nextCurve != curveScale || nextDispersion != dispersionScale ||
            nextOutline != outlineScale || nextOutlineColor != outlineColor ||
            nextOpaqueAlpha != opaqueAlpha || nextOpaqueColor != opaqueColor
        ) {
            blurRadius = nextBlur
            curveScale = nextCurve
            dispersionScale = nextDispersion
            outlineScale = nextOutline
            outlineColor = nextOutlineColor
            opaqueAlpha = nextOpaqueAlpha
            opaqueColor = nextOpaqueColor
        }
    }

    /**
     * A new frame on a root backdrop of [width] by [height] drawn under a base view scale
     * ([scaleX], [scaleY]): every node in the pool is free again.
     */
    fun beginFrame(width: Int, height: Int, scaleX: Float = 1f, scaleY: Float = 1f) {
        nodesUsed = 0
        rootWidth = width
        rootHeight = height
        rootScaleX = if (scaleX > 0.0001f) scaleX else 1f
        rootScaleY = if (scaleY > 0.0001f) scaleY else 1f
    }

    /**
     * Render nodes for this frame's panes, handed out in order and reused next frame.
     *
     * ONE SHARED NODE IS A BUG, and a quiet one. `drawRenderNode` puts a REFERENCE in the
     * display list rather than a copy, so a node recorded again before the frame is
     * rasterised shows its last contents at its last position — everywhere it was drawn.
     * With one node and six bars, five of the six vanished and the sixth appeared six
     * times in the same place. It was there from the first pane too and simply could not
     * be seen: two notification cards over a black panel refract black either way.
     *
     * Nodes are cheap to keep and expensive to churn, so the pool grows to the busiest
     * frame and then stops.
     */
    private val nodePool = ArrayList<RenderNode>(16)
    private var nodesUsed = 0

    fun nextNode(): RenderNode {
        if (nodesUsed == nodePool.size) {
            nodePool.add(RenderNode("glass-${nodePool.size}"))
        }
        return nodePool[nodesUsed++]
    }

    /** A pane's rect in root coordinates, for sampling a root-space backdrop. */
    private val paneAbs = RectF()

    /** Whether [node] covers the whole root canvas from its origin, and so is in root space. */
    fun rootSpace(node: RenderNode): Boolean =
        node.left == 0 && node.top == 0 &&
            node.width == rootWidth && node.height == rootHeight

    /**
     * Draw a rounded rectangle as a piece of glass over [source].
     *
     * Returns false when it cannot — no scene to sample, or a canvas with no render nodes
     * — so the caller can fall back to drawing the element flat rather than to drawing
     * nothing at all. Every pane on this panel is something the user needs to see.
     *
     * WHAT ACTUALLY HAPPENS, in order: the scene is drawn into a node the size of the
     * pane and shifted so the pane's own top-left is that node's origin; the node is given
     * a blur and then the refraction, so the bending acts on softened content rather than
     * on hard edges; and the result is drawn clipped to the pane's shape. Then a tint for
     * body and a lit rim for an edge, because a lens over a mostly-black panel is
     * otherwise invisible — see Glass.
     */
    fun drawPane(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        /** Its body, as it is to be drawn: the caller has already chosen it. */
        tint: Int = Glass.TINT,
        /**
         * The shape to fill, when it is not the rounded rectangle itself.
         *
         * For a ring or a partly-filled bar, [rect] is still what the lens is computed
         * against — it is the pane's extent — but only part of it is glass. A ring's
         * annulus cannot be expressed as a rounded rect, and giving one its bounding box
         * would put a pane of glass across both camera lenses.
         */
        shape: Path? = null,
        /**
         * Whether to bend the backdrop as well as blur and tint it.
         *
         * Off for shapes that are not rounded rectangles. The lens is a rounded-rect
         * distance field — that is the whole of how it knows where its edges are — so on
         * an arc it bends toward edges the shape does not have, and the result is a smear
         * rather than a lens. Blur and tint alone still read as glass; they are most of
         * what glass over a dark panel does anyway.
         */
        refract: Boolean = true,
        /** The lit rim. Off where the shape's own outline is not the pane's outline. */
        rim: Boolean = true,
        /**
         * What the pane bends: the whole panel, or something of its own. Null — or a node
         * with nothing recorded in it — when there is nothing it may sample.
         *
         * THE REFERENCE SLIDER DOES EXACTLY THIS. Its track is published as its own
         * backdrop layer and the thumb's backdrop is that layer combined with the page
         * behind — because a thumb is not lensing the wallpaper, it is lensing the track
         * it is riding. Which also solves the ordering problem here: a bar is drawn inside
         * the scene recording, so it can never sample the scene, but it can perfectly well
         * sample a node holding its own track.
         */
        source: RenderNode?,
        /**
         * The HELD look, for thumbs.
         *
         * In the reference a thumb at rest is blurred and barely lensed; pressed and held,
         * the blur goes to nothing and the lens comes fully on with chromatic aberration
         * and an ambient rim. That is the state borrowed here, at rest, because these
         * thumbs are never actually held — they are readings. One that permanently looked
         * mid-gesture would be a lie; one that permanently looks like the control's most
         * solid state is simply what the control is.
         */
        held: Boolean = false,
        /**
         * How hard this pane splits light. See Glass.ABERRATION. Zero asks for the plain
         * refraction lens with no dispersion (Glass.BUTTON_ABERRATION).
         */
        aberration: Float = Glass.ABERRATION,
        /**
         * [source] is in the canvas's current space, as [rect] is, and is never mapped to
         * root space even when it spans the root canvas from its origin (see [rootSpace]).
         * For a backdrop drawn in the same space as the panes over it — the portal sheet's.
         */
        local: Boolean = false,
        /**
         * Its corners one by one (top left, top right, bottom right, bottom left), for a pane whose
         * corners differ, as [shape] does: the lens and the rim then follow them too. Null: [radius]
         * all round.
         */
        radii: FloatArray? = null,
        /**
         * How far the canvas is turned, in degrees, for a pane drawn rotated (the pill clock's
         * hands): its rim is lit from the panel's light, not from one that turns with the pane.
         */
        lightTurn: Float = 0f,
    ): Boolean {
        val w = rect.width()
        val light = Glass.LIGHT_ANGLE - Math.toRadians(lightTurn.toDouble()).toFloat()
        val h = rect.height()
        if (w < 1f || h < 1f) return false
        val rr = radii ?: singleRadii.also {
            it[0] = radius; it[1] = radius; it[2] = radius; it[3] = radius
        }

        // GLASS WITH NOTHING BEHIND IT IS STILL GLASS, and this is the common case rather
        // than a failure. Only the OVERLAYS can bend the panel: the scene is recorded and
        // then drawn, so anything drawn inside that recording — the bars, the rings, the
        // discs behind the transport — is being drawn INTO the very node a pane would have
        // to sample, and it does not exist yet.
        //
        // Rather than dropping those back to flat paint, they get what a pane looks like
        // over nothing: a translucent body and a lit edge. That is not a consolation
        // prize — it is most of what glass over a dark panel does anyway, since bending
        // black gives you black. The refraction is worth having where there is something
        // to bend, and that is exactly where it happens: the notification cards and the
        // unlock slider, both overlays, both lying over the readout and the record.
        //
        // No source, or one with nothing recorded in it, is the same case: nothing to bend.
        val recorder = canvas as? RecordingCanvas
        if (recorder == null || source == null || !source.hasDisplayList()) {
            return drawUnbacked(canvas, rect, radius, tint, shape, rim, held, rr, light)
        }

        val paneNode = nextNode()
        paneNode.setPosition(
            Math.round(rect.left), Math.round(rect.top),
            Math.round(rect.right), Math.round(rect.bottom),
        )
        val pane = paneNode.beginRecording()
        try {
            if (!local && rootSpace(source)) {
                canvas.getMatrix(paneMatrix)
                // Strip the outer view-to-panel scale ONLY on the scaled root canvas (never on
                // intermediate panel-space RenderNodes whose dimensions already match rootWidth/Height).
                val scaledCanvas = canvas.width != rootWidth || canvas.height != rootHeight
                if (scaledCanvas && (rootScaleX != 1f || rootScaleY != 1f)) {
                    paneMatrix.postScale(1f / rootScaleX, 1f / rootScaleY)
                }
                if (axisAlignedUnit(paneMatrix)) {
                    paneMatrix.mapRect(paneAbs, rect)
                    pane.translate(-paneAbs.left, -paneAbs.top)
                } else if (sourceToPane(paneMatrix, rect, paneSource)) {
                    pane.concat(paneSource)
                } else {
                    pane.translate(-rect.left, -rect.top)
                }
            } else {
                pane.translate(-rect.left, -rect.top)
            }
            pane.drawRenderNode(source)
        } finally {
            paneNode.endRecording()
        }

        // Drive prism dispersion uniformly from the user's GlassStyle dispersion slider across all
        // panes. An explicit zero is kept: it asks for the plain refraction lens, not a default.
        val effectiveAberration = scaledAberration(aberration, dispersionScale)
        val useLens = refract && curveScale > 0.01f
        // Always let the AGSL shader handle anti-aliased edge masking for refractive rounded-rect
        // panes instead of Android's non-anti-aliased hardware canvas.clipPath().
        val useEdgeMask = useLens
        paneNode.setRenderEffect(
            when {
                useLens -> lensFor(w, h, radius, effectiveAberration, rr, useEdgeMask, if (rim) outlineScale else 0f)
                blurRadius > 0.5f -> RenderEffect.createBlurEffect(blurRadius, blurRadius, Shader.TileMode.CLAMP)
                else -> null
            },
        )

        canvas.save()
        if (shape != null) {
            canvas.clipPath(shape)
        } else if (!useLens) {
            paneClip.rewind()
            paneClip.addRoundRect(rect, rr8(rr), Path.Direction.CW)
            canvas.clipPath(paneClip)
        }
        recorder.drawRenderNode(paneNode)

        if (tint ushr 24 != 0) {
            panePaint.style = Paint.Style.FILL
            panePaint.shader = null
            panePaint.color = tint
            drawShapeOrRoundRect(canvas, rect, radius, shape, rr)
        }
        // Refractive panes apply exact opaqueness inside the AGSL shader so refraction & curved
        // specular bevels stay crisp; only paint the fallback fill when !useLens.
        if (!useLens && opaqueAlpha > 0) {
            panePaint.style = Paint.Style.FILL
            panePaint.shader = null
            panePaint.color = (opaqueColor and 0x00FFFFFF) or (opaqueAlpha shl 24)
            drawShapeOrRoundRect(canvas, rect, radius, shape, rr)
        }
        canvas.restore()

        // Refractive panes render their curved optical specular bevel directly inside the AGSL lens
        // shader (matching the glass clock with zero flat stroked outline). Only draw the fallback
        // hairline rim when refraction is disabled (e.g., Curve = 0%).
        if (!useLens && rim && outlineScale > 0.01f) {
            drawRim(canvas, rect, radius, shape, held, rr, light)
        }

        return true
    }

    /**
     * A pane with no backdrop to sample: body and dynamic edge rim, no lens.
     */
    private fun drawUnbacked(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        tint: Int,
        shape: Path?,
        rim: Boolean,
        held: Boolean,
        rr: FloatArray,
        light: Float = Glass.LIGHT_ANGLE,
    ): Boolean {
        if (!canvas.isHardwareAccelerated) return false
        if (tint ushr 24 != 0) {
            panePaint.shader = null
            panePaint.style = Paint.Style.FILL
            panePaint.color = tint
            drawShapeOrRoundRect(canvas, rect, radius, shape, rr)
        }
        if (opaqueAlpha > 0) {
            panePaint.shader = null
            panePaint.style = Paint.Style.FILL
            panePaint.color = (opaqueColor and 0x00FFFFFF) or (opaqueAlpha shl 24)
            drawShapeOrRoundRect(canvas, rect, radius, shape, rr)
        }
        if (rim && outlineScale > 0.01f) {
            drawRim(canvas, rect, radius, shape, held, rr, light)
        }
        return true
    }

    private fun drawShapeOrRoundRect(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        shape: Path?,
        rr: FloatArray,
    ) {
        when {
            shape != null -> canvas.drawPath(shape, panePaint)
            rr.all { it == radius } -> canvas.drawRoundRect(rect, radius, radius, panePaint)
            else -> {
                paneClip.rewind()
                paneClip.addRoundRect(rect, rr8(rr), Path.Direction.CW)
                canvas.drawPath(paneClip, panePaint)
            }
        }
    }

    /**
     * Dynamic bevel/specular rim rendered with AGSL [Glass.ambient] (for held knobs/thumbs)
     * or [Glass.highlight] (for glass cards, tiles, and notification bubbles).
     */
    private fun drawRim(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        shape: Path?,
        held: Boolean,
        rr: FloatArray,
        light: Float,
    ) {
        val w = rect.width()
        val h = rect.height()
        if (w < 2f || h < 2f) return
        val baseWidth = if (held) 0.85f else 1.05f
        val strokeW = minOf(baseWidth * outlineScale.coerceIn(0.4f, 1.8f), minOf(w, h) * 0.042f).coerceIn(0.6f, 2.0f)
        val inset = strokeW * 0.5f
        rimRect.set(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset)
        if (rimRect.width() < 1f || rimRect.height() < 1f) return

        val shader = if (held) Glass.ambient else Glass.highlight
        shader.setFloatUniform("size", w, h)
        shader.setFloatUniform("cornerRadii", rr[0], rr[1], rr[2], rr[3])
        shader.setFloatUniform("angle", light)
        shader.setFloatUniform("falloff", Glass.LIGHT_FALLOFF)
        // Delicate crystalline specular rim (never a flat painted outline).
        val rimAlpha = Math.round(0x3A * outlineScale.coerceIn(0f, 2f)).coerceIn(0, 255)
        val rimCol = (outlineColor and 0x00FFFFFF) or (rimAlpha shl 24)
        shader.setColorUniform("color", rimCol)
        rimShift.setTranslate(rect.left, rect.top)
        shader.setLocalMatrix(rimShift)

        panePaint.style = Paint.Style.STROKE
        panePaint.strokeWidth = strokeW
        panePaint.shader = shader
        panePaint.alpha = if (held) {
            Math.round(Glass.AMBIENT_ALPHA * 255f).coerceIn(0, 255)
        } else {
            255
        }
        // Always stroke the anti-aliased inset rounded rect directly (no jagged hardware clipPath).
        if (rr.all { it == radius }) {
            val r = (radius - inset).coerceAtLeast(0f)
            canvas.drawRoundRect(rimRect, r, r, panePaint)
        } else {
            paneClip.rewind()
            for (i in 0..3) {
                val r = (rr[i] - inset).coerceAtLeast(0f)
                rimRadii8[i * 2] = r
                rimRadii8[i * 2 + 1] = r
            }
            paneClip.addRoundRect(rimRect, rimRadii8, Path.Direction.CW)
            canvas.drawPath(paneClip, panePaint)
        }
        panePaint.shader = null
        panePaint.alpha = 255
        shader.setLocalMatrix(null)
    }

    private fun rr8(rr: FloatArray): FloatArray {
        for (i in 0..3) {
            paneRadii8[i * 2] = rr[i]
            paneRadii8[i * 2 + 1] = rr[i]
        }
        return paneRadii8
    }

    private data class LensKey(
        val w: Int,
        val h: Int,
        val r0: Int,
        val r1: Int,
        val r2: Int,
        val r3: Int,
        val ab: Int,
        val mask: Boolean,
        val blur: Float,
        val curve: Float,
        val outline: Float,
        val outlineColor: Int,
        val opaqueAlpha: Int,
        val opaqueColor: Int,
        val aberration: Float,
    )

    private fun lensFor(
        w: Float,
        h: Float,
        radius: Float,
        aberration: Float,
        rr: FloatArray,
        edgeMask: Boolean,
        outline: Float = outlineScale,
    ): RenderEffect {
        val key = LensKey(
            w = Math.round(w),
            h = Math.round(h),
            r0 = Math.round(rr[0]),
            r1 = Math.round(rr[1]),
            r2 = Math.round(rr[2]),
            r3 = Math.round(rr[3]),
            ab = Math.round(aberration * 8f).coerceIn(0, 255),
            mask = edgeMask,
            blur = blurRadius,
            curve = curveScale,
            outline = outline,
            outlineColor = outlineColor,
            opaqueAlpha = opaqueAlpha,
            opaqueColor = opaqueColor,
            aberration = aberration,
        )
        lensCache[key]?.let { return it }

        val short = minOf(w, h)
        val shader = if (aberration > 0f) Glass.dispersion else Glass.refraction
        shader.setFloatUniform("size", w, h)
        shader.setFloatUniform("offset", 0f, 0f)
        shader.setFloatUniform("cornerRadii", rr[0], rr[1], rr[2], rr[3])
        val hCap = minOf(short * 0.46f, minOf(short * Glass.HEIGHT, 34f) * curveScale.coerceIn(0f, 2.5f)).coerceAtLeast(1f)
        shader.setFloatUniform("refractionHeight", hCap)
        shader.setFloatUniform(
            "refractionAmount", -minOf(short * 0.48f, minOf(short * Glass.AMOUNT, 36f) * curveScale.coerceIn(0f, 2.5f)),
        )
        shader.setFloatUniform("depthEffect", Glass.DEPTH)
        shader.setFloatUniform("edgeMask", if (edgeMask) 1f else 0f)
        shader.setFloatUniform("outlineStrength", outline)
        shader.setColorUniform("outlineColor", outlineColor)
        shader.setFloatUniform("opaqueness", (opaqueAlpha / 255f).coerceIn(0f, 1f))
        shader.setColorUniform("opaqueColor", (opaqueColor and 0x00FFFFFF) or (0xFF shl 24))
        if (aberration > 0f) shader.setFloatUniform("chromaticAberration", aberration)

        val runtime = RenderEffect.createRuntimeShaderEffect(shader, "content")
        val lens = if (blurRadius > 0.5f) {
            RenderEffect.createChainEffect(
                runtime,
                RenderEffect.createBlurEffect(blurRadius, blurRadius, Shader.TileMode.CLAMP),
            )
        } else {
            runtime
        }
        lensCache[key] = lens
        return lens
    }

    // Different per-element materials coexist. A new corner shape only retires the
    // least recently used lens, keeping the other tiles and notification cards warm.
    private val lensCache = object : java.util.LinkedHashMap<LensKey, RenderEffect>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LensKey, RenderEffect>?): Boolean =
            size > LENS_CACHE_MAX
    }

    private val paneClip = Path()
    private val panePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimShift = Matrix()
    private val rimRect = RectF()
    private val paneRadii8 = FloatArray(8)
    private val rimRadii8 = FloatArray(8)
    private val singleRadii = FloatArray(4)
    private val paneMatrix = Matrix()
    private val paneSource = Matrix()
    private val matrixValues = FloatArray(9)

    private fun axisAlignedUnit(m: Matrix): Boolean {
        m.getValues(matrixValues)
        return matrixValues[Matrix.MSKEW_X] == 0f && matrixValues[Matrix.MSKEW_Y] == 0f &&
            kotlin.math.abs(matrixValues[Matrix.MSCALE_X] - 1f) < 0.001f &&
            kotlin.math.abs(matrixValues[Matrix.MSCALE_Y] - 1f) < 0.001f
    }

    companion object {
        /** How many distinct pane shapes to keep lenses for. See lensFor. */
        const val LENS_CACHE_MAX = 96

        /** The pane's dispersion after the user's GlassStyle dispersion scale; zero stays zero. */
        fun scaledAberration(aberration: Float, dispersionScale: Float): Float =
            if (dispersionScale <= 0.02f) 0f
            else (aberration.coerceAtLeast(0f) * dispersionScale).coerceIn(0f, 3f)

        /** No rotation or skew: rectangles stay upright. A 90° turn keeps them rectangles, but not upright. */
        fun axisAligned(m: Matrix): Boolean {
            val v = FloatArray(9)
            m.getValues(v)
            return v[Matrix.MSKEW_X] == 0f && v[Matrix.MSKEW_Y] == 0f
        }

        /**
         * Into [out], what draws a root-space backdrop inside a pane at [rect] drawn under
         * [canvas]: the canvas undone, then the pane's corner made the origin. False when the
         * canvas cannot be undone (scaled to nothing).
         */
        fun sourceToPane(canvas: Matrix, rect: RectF, out: Matrix): Boolean {
            if (!canvas.invert(out)) return false
            out.postTranslate(-rect.left, -rect.top)
            return true
        }
    }
}
