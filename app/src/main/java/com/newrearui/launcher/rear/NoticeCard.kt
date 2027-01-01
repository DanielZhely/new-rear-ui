package com.newrearui.launcher.rear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderNode
import android.text.TextPaint
import android.text.TextUtils
import com.newrearui.launcher.Panel
import com.newrearui.launcher.data.GlassStyle
import com.newrearui.launcher.data.MaterialYouPalette
import com.newrearui.launcher.data.PanelTheme

/**
 * A notification's card, drawn as the panel drew its own strip (RearDialView.drawNoticeRow,
 * drawGlassNotice, drawNotice): the app's name small and dim, the title, the text, the app's
 * icon on the right, in the notification's colour; under GLASS a pane of the notification's
 * ground at the panel's alpha, under ORIGINAL that ground flat. In panel units, [rect] one
 * card's height.
 */
class NoticeCard(
/** The panel's face; nothing is drawn before there is one. */
private val face: () -> PanelType.Face?,
/** The display's own corner, in panel units: a card up against the top follows it. */
private val corner: () -> Float,
/** An app's icon by package, or null for none. */
private val icon: (String) -> Bitmap?,
) {
    /**
     * The panel's look for a notification: the theme, the text's colour, and the card's body. Under
     * ORIGINAL that is the notification's ground; under GLASS there is no ground to choose (the
     * settings offer none), and the card is clear glass in Glass settings' tint, as every other pane
     * (SheetTint.of).
     */
    class Look(
        val theme: PanelTheme,
        val text: Int,
        val ground: Int,
        val glassTint: Int,
        val palette: MaterialYouPalette = MaterialYouPalette.DEFAULT,
        val style: GlassStyle? = null,
        val glassEnabled: Boolean = true,
        val bodyColor: Int? = null,
    ) {
        val surfaceTheme: PanelTheme
            get() = if (theme.isGlass && !glassEnabled) PanelTheme.MIUIX else theme
    }

    private val glass = GlassPainter()
    private var backdrop: RenderNode? = null
    private var backdropLuminance: FloatArray? = null
    private var backdropMean = 0.5f
    private var backdropLocal = false
    private var backdropBlend = 1f
    private val sampleRect = RectF()
    private val panelMatrix = android.graphics.Matrix()
    private var scaleX = 1f
    private var scaleY = 1f

    /** Call once per frame on the render thread before drawing cards/clear pills with real dynamic glass. */
    fun beginFrame(
        backdrop: RenderNode?,
        luminance: FloatArray? = null,
        meanLuminance: Float = 0.5f,
        scaleX: Float = 1f,
        scaleY: Float = 1f,
        style: GlassStyle? = null,
        local: Boolean = false,
        backdropBlend: Float = 1f,
    ) {
        this.backdrop = backdrop
        this.backdropBlend = backdropBlend
        this.backdropLuminance = luminance
        this.backdropMean = meanLuminance
        this.backdropLocal = local
        this.scaleX = if (scaleX > 0.0001f) scaleX else 1f
        this.scaleY = if (scaleY > 0.0001f) scaleY else 1f
        glass.beginFrame(Panel.WIDTH, Panel.HEIGHT, this.scaleX, this.scaleY)
        glass.configure(style)
    }

    private val label = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val heading = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val ground = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dest = RectF()
    private val shape = android.graphics.Path()
    private val cornerRadii = FloatArray(4)
    private val cornerRadii8 = FloatArray(8)
    /**
     * The face the paints were set to. ONLY WHEN IT CHANGES: PanelType's set clears the weight
     * and puts it back, and a paint then builds its font again — twice a row, every frame, it
     * was what held the list well under the display's rate while it moved.
     */
    private var faced: PanelType.Face? = null
    /** Lines already cut to their room, by text, paint and width: cut once, not every frame. */
    private val fitted = HashMap<String, String>()
    private var sheen: android.graphics.Shader? = null
    private var edge: android.graphics.Shader? = null
    private var gradientFor = 0L
    private val gradientShift = android.graphics.Matrix()

    private fun line(text: String, paint: TextPaint, room: Float, which: Char): String {
        val key = "$which${room.toInt()}|$text"
        fitted[key]?.let { return it }
        if (fitted.size > 256) fitted.clear()
        return fit(text, paint, room).also { fitted[key] = it }
    }

    /**
     * [square]: the corners that run off the display stay square, as the panel's strip's did.
     * [screenTop]: where the card's top is on the rear, in panel units, for its top-right corner.
     */
    /**
     * [body]: how much of the message line shows, 0 to 1, for it fading in or out.
     * [from], [turn]: the notification this one is taking the place of, and how far the change has
     * gone, 0 to 1. What differs between the two turns as the track's name and the clock's digits
     * do (RearDialView.rolling): the old line down and out of its band, the new one in from above,
     * nothing fading; the icon the same, in its square. What is the same in both stays still.
     */
    fun draw(
        canvas: Canvas, rect: RectF, item: NoticeShade.Item, alpha: Float, square: Boolean, screenTop: Float, look: Look,
        body: Float = 1f, from: NoticeShade.Item? = null, turn: Float = 1f,
    ) {
        val was = from?.takeIf { turn < 1f }
        val l = look
        val f = face() ?: return
        if (f !== faced) {
            f.set(label, PanelType.BODY)
            f.set(heading, PanelType.BODY)
            label.textSize = 18f * f.scale
            heading.textSize = 22.5f * f.scale
            fitted.clear()
            faced = f
        }
        val a = (alpha * 255).toInt().coerceIn(0, 255)
        val st = l.surfaceTheme
        val r = if (st.isModernFlat) RearThemeLook.noticeRadius(st) else RADIUS
        shape.rewind()
        // Up against the top, the top-right corner follows the display's own, at the card's inset
        // (GlassCard.innerRadius, as the panel's strip's did), and turns back into the card's own
        // corner as the card moves down from there.
        val fitted = GlassCard.innerRadius(corner(), MARGIN, r)
        val away = ((screenTop - MARGIN) / CORNER_EASE).coerceIn(0f, 1f)
        val rawTr = if (square) 0f else fitted + (r - fitted) * away
        // Quantize animated top-right radius so scrolling doesn't compile 40+ one-off lens shaders.
        val tr = if (square || away <= 0f || away >= 1f) rawTr else (kotlin.math.round(rawTr / 4f) * 4f)
        val radii = cornerRadii
        if (square) {
            radii[0] = 0f; radii[1] = 0f; radii[2] = 0f; radii[3] = r
            cornerRadii8[0] = 0f; cornerRadii8[1] = 0f
            cornerRadii8[2] = 0f; cornerRadii8[3] = 0f
            cornerRadii8[4] = 0f; cornerRadii8[5] = 0f
            cornerRadii8[6] = r; cornerRadii8[7] = r
        } else {
            radii[0] = r; radii[1] = tr; radii[2] = r; radii[3] = r
            cornerRadii8[0] = r; cornerRadii8[1] = r
            cornerRadii8[2] = tr; cornerRadii8[3] = tr
            cornerRadii8[4] = r; cornerRadii8[5] = r
            cornerRadii8[6] = r; cornerRadii8[7] = r
        }
        shape.addRoundRect(rect, cornerRadii8, android.graphics.Path.Direction.CW)
        when {
            st.isGlass -> pane(canvas, shape, rect, r, radii, alpha, l)
            st.isModernFlat -> RearThemeLook.drawModernCard(
                canvas,
                shape,
                fill = RearThemeLook.noticeCardFill(st, l.palette),
                border = RearThemeLook.noticeCardBorder(st, l.palette),
                paint = ground,
                alpha = alpha,
            )
            else -> {
                ground.color = l.ground or (0xFF shl 24)
                ground.alpha = a
                canvas.drawPath(shape, ground)
            }
        }
        val h = rect.height()
        val size = h * 0.56f
        val iconLeft = rect.right - (if (square) 48f else 34f) - size
        val iconTop = rect.top + (h - size) / 2f
        iconPaint.alpha = a
        fun icon(pkg: String, dy: Float) = icon(pkg)?.let { icon ->
            dest.set(iconLeft, iconTop + dy, iconLeft + size, iconTop + size + dy)
            canvas.drawBitmap(icon, null, dest, iconPaint)
        }
        if (was != null && was.pkg != item.pkg) {
            canvas.save()
            canvas.clipRect(iconLeft, iconTop, iconLeft + size, iconTop + size)
            icon(was.pkg, turn * size)
            icon(item.pkg, -(1f - turn) * size)
            canvas.restore()
        } else {
            icon(item.pkg, 0f)
        }
        val left = rect.left + 26f
        val room = iconLeft - 26f - left
        val appInk = RearThemeLook.noticeAppTint(st, l.palette, l.text)
        val titleInk = RearThemeLook.noticeText(st, l.palette, l.text)
        val bodyInk = RearThemeLook.noticeBodyInk(st, l.palette, l.text, bodyOverride = l.bodyColor)
        // One line: still if it says what it said, turned if it does not.
        fun row(now: String, before: String?, paint: TextPaint, baseline: Float) {
            if (before == null || before == now) {
                if (now.isNotEmpty()) canvas.drawText(now, left, baseline, paint)
                return
            }
            val band = paint.textSize * 1.35f
            canvas.save()
            canvas.clipRect(left, baseline - paint.textSize, left + room, baseline - paint.textSize + band)
            if (before.isNotEmpty()) canvas.drawText(before, left, baseline + turn * band, paint)
            if (now.isNotEmpty()) canvas.drawText(now, left, baseline - (1f - turn) * band, paint)
            canvas.restore()
        }
        label.color = appInk
        label.alpha = if (st.isModernFlat) (a * 0.92f).toInt() else (a * 0.6f).toInt()
        row(line(item.app.uppercase(), label, room, 'a'), was?.let { line(it.app.uppercase(), label, room, 'a') }, label, rect.top + h * 0.30f)
        heading.color = titleInk
        heading.alpha = a
        row(
            line(item.title.ifBlank { item.app }, heading, room, 't'),
            was?.let { line(it.title.ifBlank { it.app }, heading, room, 't') }, heading, rect.top + h * 0.56f,
        )
        if (body > 0f) {
            label.color = bodyInk
            label.alpha = if (st.isModernFlat) (a * body * 0.92f).toInt() else (a * body).toInt()
            row(
                if (item.text.isNotBlank()) line(item.text, label, room, 'b') else "",
                was?.let { if (it.text.isNotBlank()) line(it.text, label, room, 'b') else "" }, label, rect.top + h * 0.80f,
            )
        }
    }

    /**
     * Real dynamic glass via [GlassPainter] (AGSL refraction, dispersion, directional specular rim,
     * and backdrop-luminance reactive tint), falling back to a clean sheen+rim only on software canvases.
     */
    private fun pane(
        canvas: Canvas,
        shape: android.graphics.Path,
        rect: RectF,
        radius: Float,
        radii: FloatArray,
        alpha: Float,
        l: Look,
    ) {
        val cells = backdropLuminance
        val localLum = if (cells != null) {
            canvas.getMatrix(panelMatrix)
            if (scaleX != 1f || scaleY != 1f) panelMatrix.postScale(1f / scaleX, 1f / scaleY)
            panelMatrix.mapRect(sampleRect, rect)
            GlassLuminance.average(cells, sampleRect.left, sampleRect.top, sampleRect.right, sampleRect.bottom, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat())
        } else {
            backdropMean
        }
        val tint = SheetTint.surfaceOf(true, l.style, localLum, backdropMean)
        glass.configure(l.style)
        val fading = alpha < 0.996f
        val layer = if (fading) {
            canvas.saveLayerAlpha(rect.left - 8f, rect.top - 8f, rect.right + 8f, rect.bottom + 8f, (255 * alpha).toInt().coerceIn(0, 255))
        } else -1
        val drawn = try {
            val source = backdrop
            val blending = source != null && backdropBlend < .999f && canvas.isHardwareAccelerated
            if (blending) {
                glass.drawPane(canvas, rect, radius, tint, shape, source = null, radii = radii)
            }
            val blendLayer = if (blending) {
                canvas.saveLayerAlpha(rect, (backdropBlend * 255f).toInt())
            } else -1
            try {
                glass.drawPane(
                    canvas,
                    rect,
                    radius,
                    tint,
                    shape = shape,
                    source = source,
                    local = backdropLocal,
                    radii = radii,
                )
            } finally {
                if (blendLayer >= 0) canvas.restoreToCount(blendLayer)
            }
        } finally {
            if (layer >= 0) canvas.restoreToCount(layer)
        }
        if (drawn) return
        // Software-canvas fallback
        ground.shader = null
        ground.style = Paint.Style.FILL
        ground.color = tint
        ground.alpha = (Color.alpha(tint) * alpha).toInt()
        canvas.drawPath(shape, ground)
        val size = (rect.width().toLong() shl 32) or rect.height().toLong()
        if (size != gradientFor || sheen == null) {
            gradientFor = size
            sheen = android.graphics.LinearGradient(
                0f, 0f, rect.width() * 0.45f, rect.height(),
                (SHEEN_ALPHA shl 24) or 0xFFFFFF, 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP,
            )
            edge = android.graphics.LinearGradient(
                0f, 0f, 0f, rect.height(),
                (EDGE_TOP_ALPHA shl 24) or 0xFFFFFF, (EDGE_BOTTOM_ALPHA shl 24) or 0xFFFFFF,
                android.graphics.Shader.TileMode.CLAMP,
            )
        }
        gradientShift.setTranslate(rect.left, rect.top)
        sheen!!.setLocalMatrix(gradientShift)
        edge!!.setLocalMatrix(gradientShift)
        ground.color = 0xFFFFFFFF.toInt()
        ground.alpha = (255 * alpha).toInt()
        ground.shader = sheen
        canvas.drawPath(shape, ground)
        ground.shader = edge
        ground.style = Paint.Style.STROKE
        ground.strokeWidth = EDGE_WIDTH
        canvas.drawPath(shape, ground)
        ground.shader = null
        ground.style = Paint.Style.FILL
    }

    private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3f
    }

    /**
     * The clear button: a pill circle matching the current theme with an X in the centre and no outer halo.
     */
    fun drawClear(canvas: Canvas, c: NoticeShade.Clear, look: Look, bin: Boolean = false) {
        val r = c.size / 2f
        val st = look.surfaceTheme
        dest.set(c.cx - r, c.cy - r, c.cx + r, c.cy + r)
        shape.rewind()
        shape.addOval(dest, android.graphics.Path.Direction.CW)
        when {
            st.isGlass -> {
                cornerRadii[0] = r; cornerRadii[1] = r; cornerRadii[2] = r; cornerRadii[3] = r
                pane(canvas, shape, dest, r, cornerRadii, c.alpha, look)
            }
            st.isModernFlat -> RearThemeLook.drawModernCard(
                canvas,
                shape,
                fill = RearThemeLook.tileOnFill(st, look.palette),
                border = RearThemeLook.noticeCardBorder(st, look.palette),
                paint = ground,
                alpha = c.alpha,
            )
            else -> {
                ground.shader = null
                ground.style = Paint.Style.FILL
                ground.color = look.ground or (0xFF shl 24)
                ground.alpha = (255 * c.alpha).toInt()
                canvas.drawPath(shape, ground)
            }
        }
        val arm = r * 0.32f
        crossPaint.color = if (st.isModernFlat) {
            RearThemeLook.tileOnInk(st, look.palette)
        } else {
            RearThemeLook.noticeText(st, look.palette, look.text)
        }
        crossPaint.alpha = (255 * c.alpha).toInt()
        if (bin) {
            // A bin, for a screenshot's delete (ShotPolaroid): its lid and handle, its body, two ribs.
            val top = c.cy - arm * 0.7f
            canvas.drawLine(c.cx - arm, top, c.cx + arm, top, crossPaint)
            canvas.drawLine(c.cx - arm * 0.35f, top - arm * 0.3f, c.cx + arm * 0.35f, top - arm * 0.3f, crossPaint)
            val l = c.cx - arm * 0.72f; val rr = c.cx + arm * 0.72f; val b = c.cy + arm
            canvas.drawLine(l, top, l + arm * 0.1f, b, crossPaint)
            canvas.drawLine(rr, top, rr - arm * 0.1f, b, crossPaint)
            canvas.drawLine(l + arm * 0.1f, b, rr - arm * 0.1f, b, crossPaint)
            canvas.drawLine(c.cx - arm * 0.22f, top + arm * 0.35f, c.cx - arm * 0.22f, b - arm * 0.3f, crossPaint)
            canvas.drawLine(c.cx + arm * 0.22f, top + arm * 0.35f, c.cx + arm * 0.22f, b - arm * 0.3f, crossPaint)
        } else {
            canvas.drawLine(c.cx - arm, c.cy - arm, c.cx + arm, c.cy + arm, crossPaint)
            canvas.drawLine(c.cx - arm, c.cy + arm, c.cx + arm, c.cy - arm, crossPaint)
        }
    }

    /** One line, cut to [width]. */
    private fun fit(text: String, paint: TextPaint, width: Float): String =
        TextUtils.ellipsize(text.replace('\n', ' '), paint, width, TextUtils.TruncateAt.END).toString()

    companion object {
        /** RearDialView's GLASS_NOTICE_RADIUS and GLASS_NOTICE_ALPHA, GlassCard.MIN: the panel's strip's. */
        const val RADIUS = 22f
        const val GLASS_ALPHA = 0xB0
        const val MARGIN = 14f
        /** The panel's own notification's height (RearDialView.NOTICE_H): a quarter of it. */
        const val HEIGHT = NoticeShade.ROW_H
        /** The made-up glass: its sheen at the top left, its edge lit at the top and fading down. */
        private const val SHEEN_ALPHA = 0x2E
        private const val EDGE_TOP_ALPHA = 0x66
        private const val EDGE_BOTTOM_ALPHA = 0x14
        private const val EDGE_WIDTH = 1.5f
        /** Over how far down from the top a card's top-right corner turns from the display's into its own. */
        private const val CORNER_EASE = 60f
    }
}
