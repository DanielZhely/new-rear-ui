package com.newrearui.launcher.ui

import android.content.Context
import com.newrearui.launcher.Panel
import com.newrearui.launcher.rear.SnapPanel
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Camera
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.SystemClock
import android.text.TextPaint
import android.view.View
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * WHAT IS SHARED GOES TO THE BACK, SEEN ON THE FRONT (the owner, 2026-11-19). The movement is the
 * 18 Pro's own — a small card in the back screen's shape rises, turns over as a card turned to the
 * other side of the phone, and is gone into the top of the screen — and the show is ours ("more
 * spectacular": a card that only turned violet was not one):
 *
 *  - the front dims a little, so that what follows is the only light on it;
 *  - the card is a pane of the app's dark glass with the two lenses, holding what was shared, and
 *    it is JELLY: it pops in past its size, shudders when touched, stretches as it sets off;
 *  - THE WAND FROM THE ICON comes in from below, draws back, and flicks its tip onto the card;
 *  - where it touches there is a flash, a burst of sparks and the icon's stars, and A WAVE RUNS
 *    OUT THROUGH THE CARD ITSELF — what is on it bends and splits into colours as the wave passes
 *    ([WAVE], a shader over the card's own picture) — leaving the glass alight behind it, the
 *    app's violet and rose flowing over it, a glint running round its rim;
 *  - it TURNS UPSIDE DOWN where it stands, half round in its own plane — the back screen is the
 *    other way up from here — and then rises trailing dust of light and GOES OVER THE TOP EDGE
 *    OF THE PHONE: tipping away from us about its own width, top first, as a card laid over the
 *    edge to the back, until it is edge-on, a line of light at the top of the screen, which draws
 *    in to where a last ring opens and goes (the owner, 2026-11-19: "upside down first, and then
 *    ... as if it's going on the back display"; the turn about its upright was the wrong one).
 *
 * [onTurn] is told as it turns over — the back is lit then — and [onDone] at the end. Times are
 * parts of the whole flight (0 to 1); sizes, parts of the card's height.
 */
class ShareFlyView(context: Context) : View(context) {
    var picture: Bitmap? = null
    var words: String = ""
    /** For shared words: the app they came out of, heading the card as on the back. */
    var fromName: String = ""
    var fromIcon: android.graphics.drawable.Drawable? = null
    /** The size the back writes shared words at (its slider's, in its own measures); 0 for as large as they fit. */
    var wordsSize: Float = 0f
    var onTurn: (() -> Unit)? = null
    var onDone: (() -> Unit)? = null

    private var armed = false
    private var startMs = 0L
    private var turned = false
    private var done = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val card = RectF()
    private val box = RectF()
    private val star = Path()
    private val clipPath = Path()
    private val camera = Camera()
    private val matrix = Matrix()
    private var glow: BlurMaskFilter? = null
    private var soft: BlurMaskFilter? = null
    private var face: Bitmap? = null
    private var faceBare: Bitmap? = null
    /**
     * A PIECE CUT FROM THE FRONT SCREEN FLIES TO THE CARD (the owner, 2026-11-19): where the piece
     * stood on the screen, in parts of the screen's width and height. With it, the card comes up
     * empty and the picture leaves its place on the screen for its place on the card, there — the
     * two exactly over one another — as the wand strikes.
     */
    var flyFrom: RectF? = null
    private val flyAt = RectF()
    private val onScreen = IntArray(2)
    private var wave: RuntimeShader? = null
    private var waveFailed = false
    private var waveContent: Bitmap? = null
    private val rimLight = SweepGradient(0f, 0f, intArrayOf(ACCENT, ROSE, ACCENT_PALE, VIOLET, ACCENT), null)
    private val beamLight = SweepGradient(0f, 0f, BEAM, BEAM_AT)
    private val flashLight = RadialGradient(
        0f, 0f, 1f,
        intArrayOf(WHITE, ACCENT_PALE and 0x00FFFFFF or (0x99 shl 24), 0x00C26BFF),
        floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP,
    )

    private fun setWaveContent(shader: RuntimeShader, bitmap: Bitmap) {
        if (waveContent === bitmap) return
        shader.setInputShader("content", BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
        waveContent = bitmap
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == oldw) return
        // The compiled card dimensions follow the front window width.
        waveContent = null
        face?.takeIf { !it.isRecycled }?.recycle()
        face = null
        faceBare?.takeIf { !it.isRecycled }?.recycle()
        faceBare = null
    }

    /** The sparks: each its way out, its speed, its size, how long it lasts and which colour, made once. */
    private val sparks = FloatArray(SPARKS * 5).also { a ->
        var seed = 0x2545F491
        fun next(): Float { seed = seed * 1103515245 + 12345; return ((seed ushr 8) and 0xFFFF) / 65535f }
        for (i in 0 until SPARKS) {
            a[i * 5] = next() * 6.2832f
            a[i * 5 + 1] = 0.55f + next() * 1.5f
            a[i * 5 + 2] = 0.012f + next() * 0.022f
            a[i * 5 + 3] = 0.45f + next() * 0.5f
            a[i * 5 + 4] = next()
        }
    }

    /**
     * Begin — at the first frame that is really drawn, not now: the app may be starting cold, and
     * the window is not up for a second or two after this is asked. Counted from the asking, the
     * whole flight was over before anything was on the screen (seen on a cold start, 2026-11-19).
     */
    fun play() { armed = true; invalidate() }

    private fun smooth(a: Float, b: Float, x: Float): Float { val u = ((x - a) / (b - a)).coerceIn(0f, 1f); return u * u * (3f - 2f * u) }
    /** Seconds since [at] (a part of the flight); below 0 before it. */
    private fun since(t: Float, at: Float) = (t - at) * TOTAL_MS / 1000f
    /** A shudder that dies away: 0 before it begins. */
    private fun shudder(s: Float, size: Float, rate: Float, die: Float) = if (s <= 0f) 0f else size * exp(-die * s) * sin(rate * s)
    private fun tone(k: Float) = when { k < 0.34f -> WHITE; k < 0.67f -> ACCENT_PALE; else -> ROSE }

    /** The card's own picture, made once: the dark glass, what was shared on it, the two lenses. */
    private fun faceOf(cw: Int, ch: Int, bare: Boolean = false): Bitmap = (if (bare) faceBare else face) ?: Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888).also { bmpOut ->
        val c = Canvas(bmpOut)
        val w = cw.toFloat(); val h = ch.toFloat()
        val r = h * 0.17f
        val clip = Path().apply { addRoundRect(RectF(0f, 0f, w, h), r, r, Path.Direction.CW) }
        c.clipPath(clip)
        paint.shader = null; paint.maskFilter = null; paint.style = Paint.Style.FILL
        val bmp = picture
        // Under words, nothing here: their ground is the back's own, drawn live beneath (onDraw).
        val lens = w * 0.33f
        // THE CAMERAS' PART IS BLACK (the owner, 2026-11-19), not the glass's dark grey: black
        // under a picture all over, and black beside shared words as far as the lenses go.
        paint.color = 0xFF000000.toInt()
        // (Under shared WORDS nothing is drawn here at all: their ground runs under the cameras
        // too, as it does on the back — the owner, 2026-11-19.)
        if (bmp != null || words.isEmpty()) c.drawRect(0f, 0f, w, h, paint)
        if (bmp != null && !bare) {
            // The whole of it in its room, as it first stands on the back.
            box.set(lens, 0f, w, h)
            paint.color = 0xFF000000.toInt()
            c.drawRect(box, paint)
            val s = minOf(box.width() / bmp.width, box.height() / bmp.height)
            c.save()
            c.clipRect(box)
            c.translate(box.centerX(), box.centerY()); c.scale(s, s); c.translate(-bmp.width / 2f, -bmp.height / 2f)
            paint.color = 0xFFFFFFFF.toInt()
            c.drawBitmap(bmp, 0f, 0f, paint)
            c.restore()
        } else if (words.isNotEmpty()) {
            // THE NOTE AS THE BACK HAS IT (SnapPanel.card; the owner, 2026-11-20: "the old layout is
            // showing"): a bar down the left of the words, all of the words at the size set for
            // them there — running on below their room, not cut short with dots — and where they
            // came from small at the bottom left. In the back's own measures, [k] to the card's.
            val k = h / Panel.HEIGHT
            val left = lens + SnapPanel.PAD * k
            val right = w - (SnapPanel.PAD + 14f) * k
            val chipY = h - (26f + SnapPanel.BUTTON / 2f) * k
            val side = 34f * k
            fromIcon?.let { it.setBounds(left.toInt(), (chipY - side / 2f).toInt(), (left + side).toInt(), (chipY + side / 2f).toInt()); it.draw(c) }
            text.color = WHITE; text.alpha = 0xC8; text.textSize = 24f * k
            val name = fromName.ifEmpty { "TergoUI" }
            val keep = text.breakText(name, true, right - (left + side + 12f * k), null)
            c.drawText(if (keep < name.length) name.substring(0, maxOf(0, keep - 1)) + "…" else name, left + side + 12f * k, chipY + 9f * k, text)
            text.alpha = 0xFF
            val top = (SnapPanel.TOP + SnapPanel.ICON + 6f) * k
            val bottom = h - (26f + SnapPanel.BUTTON + 16f) * k
            val textLeft = left + SnapPanel.BAR_ROOM * k
            val wide = right - textLeft
            var size = wordsSize
            var lines: List<String>
            if (size <= 0f) {
                size = SnapPanel.TEXT_MAX
                while (true) {
                    text.textSize = size * k
                    val fit = ((bottom - top) / (size * k * SnapPanel.LINE)).toInt().coerceAtLeast(1)
                    lines = wrapped(words, wide)
                    if (lines.size <= fit || size <= SnapPanel.TEXT_MIN) break
                    size = (size - 4f).coerceAtLeast(SnapPanel.TEXT_MIN)
                }
            } else {
                text.textSize = size * k
                lines = wrapped(words, wide)
            }
            val step = size * k * SnapPanel.LINE
            val tall = lines.size * step
            var y = top + ((bottom - top - tall) / 2f).coerceAtLeast(0f)
            paint.color = 0xFFE7C2FF.toInt(); paint.alpha = 0xD0
            c.drawRoundRect(left, maxOf(top, y + step * 0.1f), left + 6f * k, minOf(bottom, y + tall + step * 0.1f), 3f * k, 3f * k, paint)
            paint.alpha = 255
            c.save()
            c.clipRect(textLeft - 4f * k, top - 6f * k, w, bottom + 10f * k)
            for (line in lines) {
                y += step
                if (y > bottom + step * 1.5f) break
                c.drawText(line, textLeft, y - step * 0.24f, text)
            }
            c.restore()
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = h * 0.012f
        paint.color = 0x66FFFFFF
        c.drawCircle(lens * 0.5f, h * 0.27f, h * 0.19f, paint)
        c.drawCircle(lens * 0.5f, h * 0.73f, h * 0.19f, paint)
        paint.style = Paint.Style.FILL
        if (bare) faceBare = bmpOut else face = bmpOut
    }

    /** [all] in lines [wide] wide at the size [text] has: its own breaks kept, long lines broken at spaces. */
    private fun wrapped(all: String, wide: Float): List<String> {
        val out = ArrayList<String>()
        for (para in all.trim().split('\n')) {
            var rest = para.trim()
            while (rest.isNotEmpty() && out.size < 400) {
                val n = text.breakText(rest, true, wide, null).coerceAtLeast(1)
                if (n >= rest.length) { out += rest; break }
                val cut = rest.lastIndexOf(' ', n).takeIf { it > n / 2 } ?: n
                out += rest.substring(0, cut).trim()
                rest = rest.substring(cut).trim()
            }
        }
        return out
    }

    override fun onDraw(canvas: Canvas) {
        if (!armed) return
        if (startMs == 0L) {
            startMs = SystemClock.uptimeMillis()
            // Whoever handed this a piece of the screen to fly (CropActivity) may let go of it now.
            onFirstFrame?.let { onFirstFrame = null; post(it) }
        }
        val t = (SystemClock.uptimeMillis() - startMs) / TOTAL_MS
        if (t >= 1f) { if (!done) { done = true; onDone?.invoke() }; return }
        if (t >= RISE_AT && !turned) { turned = true; onTurn?.invoke() }
        val w = width.toFloat(); val h = height.toFloat()
        val cw = w * 0.64f; val ch = cw * 572f / 904f
        if (glow == null) { glow = BlurMaskFilter(ch * 0.12f, BlurMaskFilter.Blur.NORMAL); soft = BlurMaskFilter(ch * 0.045f, BlurMaskFilter.Blur.NORMAL) }
        paint.shader = null; paint.maskFilter = null

        // ---- the front dims, so that the card is the light on it ----
        val dim = smooth(0f, 0.1f, t) * (1f - smooth(0.88f, 1f, t))
        canvas.drawColor(((150 * dim).toInt() shl 24))

        // ---- the card: where it is, and how it is pulled about ----
        // Upside down where it stands, with a little past and back; then up to the top edge, tipping over it.
        val flipS = since(t, FLIP_AT)
        val flip = if (flipS <= 0f) 0f else (1f - exp(-7.5f * flipS) * cos(11f * flipS)).coerceIn(0f, 1.12f)
        // ALL THE WAY OVER, not to edge-on and no further (the owner, 2026-11-19): it goes on turning
        // as it leaves over the top, and the back takes the turn up from there.
        val rise = smooth(RISE_AT, EDGE_AT, t)
        val leave = smooth(EDGE_AT - 0.04f, IN_AT, t)
        val over = ((t - RISE_AT - 0.03f) / (IN_AT - RISE_AT - 0.03f)).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
        // THROUGH THE PHONE, not over its top (the owner, 2026-11-19): it rises only to where the
        // back screen lies behind this one, and there, still turning, sinks away into the glass —
        // smaller, dimmer, gone — to come out of the back screen on the other side.
        val edgeY = h * 0.17f; val midY = h * 0.5f; val topY = edgeY
        val cy = midY + (edgeY - midY) * rise
        val pop = since(t, 0f).let { 1f - exp(-9f * it) * cos(15f * it) }
        val hit = shudder(since(t, HIT_AT), 0.12f, 24f, 6f)
        val go = sin(Math.PI * rise).toFloat()
        // IT GROWS AS IT GOES (the owner, 2026-11-19): the back screen, cameras and all, is nearly
        // as wide as this one, so the card comes up to that width by the time it goes through.
        val small = 1f + (0.83f / 0.64f - 1f) * smooth(RISE_AT, IN_AT - 0.04f, t)
        val sx = pop * (1f + hit - 0.08f * go) * small
        val sy = pop * (1f - hit + 0.15f * go) * small
        val alpha = smooth(0f, 0.06f, t) * (1f - smooth(IN_AT - 0.07f, IN_AT, t))
        val lit = smooth(HIT_AT, HIT_AT + 0.16f, t)
        val shown = t < IN_AT
        card.set(-cw / 2f, -ch / 2f, cw / 2f, ch / 2f)
        val r = ch * 0.17f
        // Where the wand touches: on what was shared, right of the lenses.
        val tx = cw * 0.16f; val ty = ch * 0.06f
        val wsec = since(t, HIT_AT)

        // ---- the dust of light it leaves as it rises: born along its foot, falling behind ----
        if (THROWN && t > RISE_AT && t < 0.97f) {
            paint.style = Paint.Style.FILL
            for (i in 0 until SPARKS) {
                val born = RISE_AT + (EDGE_AT - RISE_AT) * (i / SPARKS.toFloat())
                val age = since(t, born)
                val life = sparks[i * 5 + 3] * 0.9f
                if (age <= 0f || age >= life) continue
                val u = age / life
                val by = midY + (edgeY - midY) * smooth(RISE_AT, EDGE_AT, born) + ch * 0.4f
                val bx = w / 2f + (sparks[i * 5 + 4] - 0.5f) * cw * 0.9f
                paint.color = tone(sparks[i * 5 + 4])
                paint.alpha = (230 * (1f - u) * (1f - u)).toInt()
                canvas.drawCircle(bx + sin(sparks[i * 5] + age * 5f) * ch * 0.05f, by + age * ch * 0.5f, ch * sparks[i * 5 + 2] * (1f - 0.5f * u), paint)
            }
        }

        if (shown) {
            canvas.save()
            canvas.translate(w / 2f, cy)
            // OVER THE TOP EDGE: tipping away about its own width, top first, as far as edge-on.
            if (over > 0f) {
                camera.save()
                camera.setLocation(0f, 0f, -18f)
                camera.rotateX(TIP * 180f * over)
                camera.getMatrix(matrix)
                camera.restore()
                canvas.concat(matrix)
            }
            // UPSIDE DOWN FIRST, in its own plane.
            if (flip > 0f) canvas.rotate(180f * flip)
            canvas.scale(sx, sy)
            // The light it stands in once it is alight: violet and rose, breathing.
            if (lit > 0.01f) {
                paint.style = Paint.Style.STROKE
                paint.maskFilter = glow
                paint.shader = rimLight.also {
                    matrix.setRotate((t * 520f) % 360f); it.setLocalMatrix(matrix)
                }
                paint.strokeWidth = ch * (0.09f + 0.02f * sin(t * 40f))
                paint.alpha = (235 * lit * alpha).toInt()
                canvas.drawRoundRect(card, r, r, paint)
                paint.maskFilter = null
                paint.shader = null
            }
            // The card itself, through the wave.
            val flying = flyFrom != null && picture != null && t < HIT_AT - 0.02f
            val f = faceOf(cw.toInt().coerceAtLeast(2), ch.toInt().coerceAtLeast(2), bare = flying)
            canvas.save()
            canvas.translate(card.left, card.top)
            // UNDER SHARED WORDS, THE VERY GROUND THEY WILL HAVE ON THE BACK (the owner, 2026-11-19;
            // not the glass's grey): the live cards' flowing ground in the app's accent, to scale.
            if (picture == null && words.isNotEmpty()) {
                val pw = com.newrearui.launcher.Panel.WIDTH.toFloat(); val ph = com.newrearui.launcher.Panel.HEIGHT.toFloat()
                val ground = com.newrearui.launcher.rear.LiveGround.smoothFrame(pw, ph, com.newrearui.launcher.rear.SharedPhotos.TEXT_COLOR, (SystemClock.uptimeMillis() % 3_600_000L) / 1000f, 4.3f)
                box.set(0f, 0f, cw, ch)
                clipPath.rewind(); clipPath.addRoundRect(box, r, r, Path.Direction.CW)
                canvas.save()
                canvas.clipPath(clipPath)
                if (ground != null) {
                    canvas.scale(cw / pw, ch / ph)
                    ground.alpha = (255 * alpha).toInt()
                    canvas.drawRect(0f, 0f, pw, ph, ground)
                    ground.alpha = 255
                } else {
                    paint.shader = null; paint.style = Paint.Style.FILL
                    paint.color = 0xFF2B1738.toInt(); paint.alpha = (255 * alpha).toInt()
                    canvas.drawRect(box, paint)
                }
                canvas.restore()
            }
            val shader = waveOf()
            paint.style = Paint.Style.FILL
            if (shader != null) {
                setWaveContent(shader, f)
                shader.setFloatUniform("size", cw, ch)
                shader.setFloatUniform("center", tx + cw / 2f, ty + ch / 2f)
                shader.setFloatUniform("front", if (wsec <= 0f) -1e5f else wsec / WAVE_S * cw * 1.25f)
                shader.setFloatUniform("amp", ch * 0.07f * (1f - smooth(0f, WAVE_S * 1.4f, wsec)))
                shader.setFloatUniform("lit", lit)
                shader.setFloatUniform("time", t * TOTAL_MS / 1000f)
                paint.shader = shader
                paint.alpha = (255 * alpha).toInt()
                box.set(0f, 0f, cw, ch)
                canvas.drawRoundRect(box, r, r, paint)
                paint.shader = null
            } else {
                paint.alpha = (255 * alpha).toInt()
                canvas.drawBitmap(f, 0f, 0f, paint)
            }
            canvas.restore()
            // TURNED PAST EDGE-ON, ITS BACK IS ALL LIQUID METAL (the owner, 2026-11-19): no picture
            // seen from behind, no lenses — one sheet of it, flowing.
            val backSide = over > 0.5f
            if (backSide) sheetOf()?.let { sheet ->
                // THE BACK'S OWN LIQUID METAL GROUND (ui.glass.LiquidMetal), not the rim's metal
                // spread wide — that one repeats over an area this big (the owner, 2026-11-19).
                val out = ch * 0.045f / 2f
                box.set(0f, 0f, cw + out * 2f, ch + out * 2f)
                sheet.setFloatUniform("resolution", box.width(), box.height())
                sheet.setFloatUniform("edgePx", com.newrearui.launcher.ui.glass.LiquidMetal.EDGE_PX * box.width() / com.newrearui.launcher.Panel.WIDTH)
                sheet.setFloatUniform("time", t * TOTAL_MS / 100f)
                canvas.save()
                canvas.translate(card.left - out, card.top - out)
                paint.style = Paint.Style.FILL
                paint.shader = sheet
                paint.alpha = (255 * alpha).toInt()
                canvas.drawRoundRect(box, r + out, r + out, paint)
                paint.shader = null
                canvas.restore()
            }
            // ITS RIM IS LIQUID METAL (the owner, 2026-11-19, after libraries.dev/metal): a rounded
            // bead of chrome round the card, bright and dark bands flowing along it and splitting
            // into colours at their edges, taking the app's violet once the card is alight.
            val rim = ch * 0.045f
            val metalShader = metalOf()
            if (backSide && sheetOf() != null) {
                // the back has no rim of its own
            } else if (metalShader != null) {
                metalShader.setFloatUniform("size", cw, ch)
                metalShader.setFloatUniform("radius", r)
                metalShader.setFloatUniform("rim", rim)
                // The two lenses wear it too, a finer bead (the owner, 2026-11-19).
                val gone = if (backSide) -1e5f else 0f
                metalShader.setFloatUniform("lensA", cw * 0.165f + gone, ch * 0.27f)
                metalShader.setFloatUniform("lensB", cw * 0.165f + gone, ch * 0.73f)
                metalShader.setFloatUniform("lensR", ch * 0.19f)
                metalShader.setFloatUniform("time", t * TOTAL_MS / 1000f)
                metalShader.setFloatUniform("lit", lit)
                canvas.save()
                canvas.translate(card.left, card.top)
                paint.style = Paint.Style.FILL
                paint.shader = metalShader
                paint.alpha = (255 * alpha).toInt()
                canvas.drawRect(-rim, -rim, cw + rim, ch + rim, paint)
                paint.shader = null
                canvas.restore()
            } else {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = ch * 0.02f
                paint.color = WHITE
                paint.alpha = ((80 + 120 * lit) * alpha).toInt()
                canvas.drawRoundRect(card, r, r, paint)
            }
            // THE BEAM (the owner, 2026-11-19, after libraries.dev/beam, in place of what the touch
            // threw off): from where the wand touched, a head of light with the app's violets trailing (the rainbow first; the owner asked for the theme's purple)
            // behind it runs round the card's border, glowing, on the card's own rim only;
            // it goes on running for as long as the card is here.
            if (wsec > 0f) {
                val on = (wsec / 0.12f).coerceAtMost(1f) * alpha
                val from = Math.toDegrees(Math.atan2(ty.toDouble(), tx.toDouble())).toFloat()
                fun beam(cx: Float, cy: Float, turnBy: Float, wide: Float, draw: () -> Unit) {
                    matrix.setRotate(turnBy)
                    matrix.postTranslate(cx, cy)
                    beamLight.setLocalMatrix(matrix)
                    paint.shader = beamLight
                    paint.style = Paint.Style.STROKE
                    paint.strokeCap = Paint.Cap.BUTT
                    paint.maskFilter = glow
                    paint.strokeWidth = wide * 3.2f
                    paint.alpha = (235 * on).toInt()
                    draw()
                    paint.maskFilter = soft
                    paint.strokeWidth = wide * 1.5f
                    paint.alpha = (255 * on).toInt()
                    draw()
                    paint.maskFilter = null
                    paint.strokeWidth = wide * 0.55f
                    draw()
                    paint.shader = null
                }
                beam(0f, 0f, from - 300f + wsec * 430f, ch * 0.045f) { canvas.drawRoundRect(card, r, r, paint) }
                // (The lenses have no beam: the owner wants it on the card's own rim only.)
                if (LENS_BEAM && !backSide) {
                    val lx = card.left + cw * 0.165f
                    beam(lx, card.top + ch * 0.27f, -wsec * 520f, ch * 0.03f) { canvas.drawCircle(lx, card.top + ch * 0.27f, ch * 0.19f, paint) }
                    beam(lx, card.top + ch * 0.73f, 180f - wsec * 520f, ch * 0.03f) { canvas.drawCircle(lx, card.top + ch * 0.73f, ch * 0.19f, paint) }
                }
                paint.style = Paint.Style.FILL
            }
            // The flash where it was touched.
            if (THROWN && wsec > 0f && wsec < FLASH_S) {
                val u = wsec / FLASH_S
                val fr = ch * (0.2f + 1.1f * u)
                paint.style = Paint.Style.FILL
                matrix.setScale(fr, fr)
                matrix.postTranslate(tx, ty)
                flashLight.setLocalMatrix(matrix)
                paint.shader = flashLight
                paint.alpha = (255 * (1f - u) * (1f - u)).toInt()
                canvas.drawCircle(tx, ty, fr, paint)
                paint.shader = null
            }
            paint.style = Paint.Style.FILL
            canvas.restore()
        }

        // ---- edge-on it is a line of light along the top of the screen, and it draws in to the middle ----
        if (false) {
            val draw = smooth(EDGE_AT, IN_AT, t)
            val half = cw * 0.36f * (1f - draw)
            val ly = edgeY + (topY - edgeY) * draw
            val a = smooth(EDGE_AT - 0.03f, EDGE_AT, t) * (1f - smooth(IN_AT, IN_AT + 0.04f, t))
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.maskFilter = glow
            paint.color = ACCENT
            paint.strokeWidth = ch * 0.1f
            paint.alpha = (255 * a).toInt()
            canvas.drawLine(w / 2f - half, ly, w / 2f + half, ly, paint)
            paint.maskFilter = null
            paint.color = WHITE
            paint.strokeWidth = ch * 0.03f
            canvas.drawLine(w / 2f - half, ly, w / 2f + half, ly, paint)
            paint.style = Paint.Style.FILL
        }
        // ---- where it goes in, at the top of the screen: a ring opens and goes, and a few last stars ----
        // (Not drawn: the owner did not like a ring where it went in, 2026-11-19 — it only fades.)
        val inS = -1f
        if (inS > 0f) {
            val u = (inS / 0.34f).coerceAtMost(1f)
            paint.style = Paint.Style.STROKE
            paint.maskFilter = soft
            paint.color = ACCENT
            paint.strokeWidth = ch * 0.07f * (1f - u)
            paint.alpha = (255 * (1f - u)).toInt()
            canvas.drawCircle(w / 2f, topY, ch * (0.08f + 0.62f * u), paint)
            paint.maskFilter = null
            paint.color = ACCENT_PALE
            paint.strokeWidth = ch * 0.03f * (1f - u)
            canvas.drawCircle(w / 2f, topY, ch * (0.08f + 0.62f * u), paint)
            paint.color = WHITE
            paint.strokeWidth = ch * 0.016f * (1f - u)
            canvas.drawCircle(w / 2f, topY, ch * (0.04f + 0.36f * u), paint)
            paint.style = Paint.Style.FILL
            paint.alpha = (255 * (1f - u)).toInt()
            for (i in 0 until 5) {
                val ang = 0.5f + i * 0.55f
                fourPoint(canvas, w / 2f + cos(ang) * ch * (0.2f + 0.5f * u), topY + sin(ang) * ch * (0.15f + 0.45f * u), ch * 0.05f * (1f - u))
            }
        }

        // ---- the piece cut from this screen, on its way from where it stood to its place on the card ----
        val from = flyFrom
        val pic = picture
        if (from != null && pic != null && t < HIT_AT - 0.02f) {
            getLocationOnScreen(onScreen)
            val dw: Float; val dh: Float
            context.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds.let { dw = it.width().toFloat(); dh = it.height().toFloat() }
            val go = smooth(0.03f, HIT_AT - 0.04f, t)
            // Its place on the card: the whole of it in the room right of the lenses (faceOf).
            val roomL = w / 2f - cw / 2f + cw * 0.33f; val roomT = cy - ch / 2f
            val roomW = cw * 0.67f
            val k = minOf(roomW / pic.width, ch / pic.height)
            val toW = pic.width * k; val toH = pic.height * k
            val toL = roomL + (roomW - toW) / 2f; val toT = roomT + (ch - toH) / 2f
            val fl = from.left * dw - onScreen[0]; val ft = from.top * dh - onScreen[1]
            val fw = from.width() * dw; val fh = from.height() * dh
            // A little lift on the way, as a thing thrown.
            val arc = sin(Math.PI * go).toFloat() * h * 0.03f
            flyAt.set(fl + (toL - fl) * go, ft + (toT - ft) * go - arc, 0f, 0f)
            flyAt.right = flyAt.left + fw + (toW - fw) * go
            flyAt.bottom = flyAt.top + fh + (toH - fh) * go
            paint.shader = null; paint.maskFilter = null; paint.style = Paint.Style.FILL
            paint.color = WHITE
            paint.alpha = 255
            canvas.drawBitmap(pic, null, flyAt, paint)
        }

        // ---- over the card: the sparks of the touch, the stars, and the wand ----
        canvas.save()
        canvas.translate(w / 2f, cy)
        if (THROWN && wsec > 0f && shown) {
            // THE SPARKS ARE THE SAME METAL (the owner, 2026-11-19): drops of it thrown off.
            val chrome = chromeOf()?.also {
                it.setFloatUniform("scale", ch * 0.09f)
                it.setFloatUniform("time", t * TOTAL_MS / 1000f)
            }
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            for (i in 0 until SPARKS) {
                val life = sparks[i * 5 + 3]
                if (wsec >= life) continue
                val u = wsec / life
                // Out fast and slowing, and sinking a little: each a short streak along its way.
                val far = ch * sparks[i * 5 + 1] * (1f - exp(-4.2f * wsec)) * 0.75f
                val ang = sparks[i * 5]
                val px = tx + cos(ang) * far; val py = ty + sin(ang) * far + ch * 0.5f * wsec * wsec
                val tail = ch * 0.1f * (1f - u)
                paint.color = tone(sparks[i * 5 + 4])
                paint.shader = chrome
                paint.strokeWidth = ch * sparks[i * 5 + 2] * (if (chrome != null) 1.5f else 1f) * (1f - 0.6f * u)
                paint.alpha = (255 * (1f - u * u)).toInt()
                canvas.drawLine(px - cos(ang) * tail, py - sin(ang) * tail, px, py, paint)
            }
            paint.shader = null
            if (wsec < STAR_S) {
                val u = wsec / STAR_S
                paint.style = Paint.Style.FILL
                paint.color = WHITE
                paint.shader = chrome
                paint.alpha = (255 * (1f - u)).toInt()
                for ((i, a) in floatArrayOf(-2.5f, -0.9f, 0.4f, 2.0f, 3.4f).withIndex()) {
                    val far = ch * (0.2f + 0.42f * u) * (0.8f + 0.18f * i)
                    fourPoint(canvas, tx + cos(a) * far, ty + sin(a) * far, ch * (0.06f + 0.04f * (i % 2)) * sin(Math.PI * u).toFloat().coerceAtLeast(0.15f))
                }
                paint.shader = null
            }
        }
        // FOUR SPARKS OF THE BEAM'S LIGHT, where the wand touched (the owner, 2026-11-19): the icon's
        // stars, of different sizes, each the rainbow round a white heart; they wander a little way
        // off, each its own way and not straight, and slowly fade.
        if (wsec > 0f && wsec < GLINT_S && shown) {
            val u = wsec / GLINT_S
            val out = 1f - exp(-2.6f * wsec)
            for (i in 0 until GLINTS) {
                val ang = GLINT_WAY[i]
                val far = ch * GLINT_FAR[i] * out
                val gx = tx + cos(ang) * far + sin(wsec * (2.1f + i * 0.7f) + i * 1.9f) * ch * 0.045f
                val gy = ty + sin(ang) * far + cos(wsec * (1.7f + i * 0.5f) + i * 2.3f) * ch * 0.045f - ch * 0.05f * wsec
                val size = ch * GLINT_SIZE[i] * (0.35f + 0.65f * smooth(0f, 0.12f, u)) * (1f - 0.35f * u)
                val a = (1f - u) * (1f - u) * (0.75f + 0.25f * sin(wsec * 9f + i * 1.3f))
                // ONLY THE BEAM'S LIGHT (the owner): no body to them — a star's outline drawn in the
                // rainbow, glowing as the beam on the rim glows, a bright fine line at its heart.
                paint.style = Paint.Style.STROKE
                paint.strokeJoin = Paint.Join.ROUND
                paint.shader = SweepGradient(gx, gy, GLINT, null).also { matrix.setRotate(wsec * 260f + i * 80f, gx, gy); it.setLocalMatrix(matrix) }
                paint.maskFilter = glow
                paint.strokeWidth = size * 0.5f
                paint.alpha = (200 * a).toInt()
                fourPoint(canvas, gx, gy, size)
                paint.maskFilter = soft
                paint.strokeWidth = size * 0.22f
                paint.alpha = (255 * a).toInt()
                fourPoint(canvas, gx, gy, size)
                paint.maskFilter = null
                paint.strokeWidth = size * 0.09f
                fourPoint(canvas, gx, gy, size)
                paint.shader = null
                paint.style = Paint.Style.FILL
            }
        }
        // The wand: in from below and right, drawn back, and its tip flicked onto the card.
        val wandIn = smooth(0.08f, 0.16f, t) * (1f - smooth(HIT_AT + 0.08f, HIT_AT + 0.17f, t))
        if (wandIn > 0.01f) {
            val come = smooth(0.08f, 0.22f, t)
            val back = smooth(0.2f, 0.29f, t)
            val strike = smooth(0.29f, HIT_AT, t).let { it * it }
            val recoil = shudder(since(t, HIT_AT), 0.2f, 20f, 7f)
            val away = (1f - come) * 0.8f + come * (1f - strike) * (0.2f + 0.2f * back) + Math.abs(recoil) * 0.5f
            // Up and to the left, as it lies in the icon; drawn back it leans away, and struck, a little past.
            val lean = Math.toRadians(-135.0 + 30.0 * back * (1f - strike) - 10.0 * strike * (1f - smooth(HIT_AT, HIT_AT + 0.1f, t)) + 34.0 * (1f - come)).toFloat()
            val dx = cos(lean); val dy = sin(lean)
            val tipX = tx - dx * away * ch; val tipY = ty - dy * away * ch
            val len = ch * 0.86f
            val hx = tipX - dx * len; val hy = tipY - dy * len
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = ACCENT
            paint.strokeWidth = ch * 0.12f
            paint.maskFilter = soft
            paint.alpha = (170 * wandIn).toInt()
            canvas.drawLine(hx, hy, tipX, tipY, paint)
            paint.maskFilter = null
            // THE WAND IS THE SAME METAL (the owner, 2026-11-19), all but its violet band.
            val rod = rodOf()
            if (rod != null) {
                val half = ch * 0.034f
                rod.setFloatUniform("a", hx, hy)
                rod.setFloatUniform("b", tipX, tipY)
                rod.setFloatUniform("hw", half)
                rod.setFloatUniform("time", t * TOTAL_MS / 1000f)
                paint.style = Paint.Style.FILL
                paint.shader = rod
                paint.alpha = (255 * wandIn).toInt()
                canvas.drawRect(minOf(hx, tipX) - half * 2f, minOf(hy, tipY) - half * 2f, maxOf(hx, tipX) + half * 2f, maxOf(hy, tipY) + half * 2f, paint)
                paint.shader = null
                paint.style = Paint.Style.STROKE
            } else {
                paint.color = WHITE
                paint.strokeWidth = ch * 0.062f
                paint.alpha = (255 * wandIn).toInt()
                canvas.drawLine(hx, hy, tipX, tipY, paint)
            }
            paint.alpha = (255 * wandIn).toInt()
            paint.color = VIOLET
            paint.strokeWidth = ch * 0.07f
            paint.strokeCap = Paint.Cap.BUTT
            canvas.drawLine(tipX - dx * len * 0.2f, tipY - dy * len * 0.2f, tipX - dx * len * 0.16f, tipY - dy * len * 0.16f, paint)
            paint.strokeCap = Paint.Cap.ROUND
            // Its tip burns brighter the nearer the strike.
            paint.style = Paint.Style.FILL
            paint.maskFilter = soft
            paint.color = WHITE
            paint.alpha = (255 * wandIn * (0.35f + 0.65f * strike)).toInt()
            canvas.drawCircle(tipX, tipY, ch * (0.05f + 0.05f * strike), paint)
            paint.maskFilter = null
        }
        canvas.restore()
        paint.style = Paint.Style.FILL
        postInvalidateOnAnimation()
    }

    private var metal: RuntimeShader? = null
    private var metalFailed = false
    private fun metalOf(): RuntimeShader? {
        if (metalFailed) return null
        metal?.let { return it }
        return try { RuntimeShader(METAL).also { metal = it } } catch (e: IllegalArgumentException) {
            android.util.Log.w("NewRearUiShare", "the rim's shader does not compile — a plain rim: ${e.message}")
            metalFailed = true
            null
        }
    }

    private var rodShader: RuntimeShader? = null
    private var rodFailed = false
    private fun rodOf(): RuntimeShader? {
        if (rodFailed) return null
        rodShader?.let { return it }
        return try { RuntimeShader(ROD).also { rodShader = it } } catch (e: IllegalArgumentException) {
            android.util.Log.w("NewRearUiShare", "the wand's shader does not compile — a plain wand: ${e.message}")
            rodFailed = true
            null
        }
    }

    private var sheetShader: RuntimeShader? = null
    private var sheetFailed = false
    /** The back face's metal: the back's liquid metal ground, in the rim's colours and few broad bands ([SHEET_LOOK]). */
    private fun sheetOf(): RuntimeShader? {
        if (sheetFailed) return null
        sheetShader?.let { return it }
        return try {
            com.newrearui.launcher.ui.glass.LiquidMetal.create().also {
                com.newrearui.launcher.ui.glass.LiquidMetal.look(it, SHEET_LOOK)
                sheetShader = it
            }
        } catch (e: Exception) { sheetFailed = true; null }
    }

    private var chromeShader: RuntimeShader? = null
    private var chromeFailed = false
    private fun chromeOf(): RuntimeShader? {
        if (chromeFailed) return null
        chromeShader?.let { return it }
        return try { RuntimeShader(CHROME).also { chromeShader = it } } catch (e: IllegalArgumentException) {
            android.util.Log.w("NewRearUiShare", "the sparks' shader does not compile — plain sparks: ${e.message}")
            chromeFailed = true
            null
        }
    }

    private fun waveOf(): RuntimeShader? {
        if (waveFailed) return null
        wave?.let { return it }
        return try { RuntimeShader(WAVE).also { wave = it } } catch (e: IllegalArgumentException) {
            android.util.Log.w("NewRearUiShare", "the wave's shader does not compile — the card plain: ${e.message}")
            waveFailed = true
            null
        }
    }

    /** One of the icon's stars: four points, drawn in at the waist. */
    private fun fourPoint(canvas: Canvas, x: Float, y: Float, size: Float) {
        star.rewind()
        val k = size * 0.26f
        star.moveTo(x, y - size); star.lineTo(x + k, y - k); star.lineTo(x + size, y); star.lineTo(x + k, y + k)
        star.lineTo(x, y + size); star.lineTo(x - k, y + k); star.lineTo(x - size, y); star.lineTo(x - k, y - k); star.close()
        canvas.drawPath(star, paint)
    }

    internal companion object {
        /** Run once, as the next flight's first frame is drawn (main thread). */
        @Volatile var onFirstFrame: Runnable? = null
        const val TOTAL_MS = 2700f
        /** The wand's tip meets the card; it turns upside down; it sets off and tips over; it is edge-on at the top; it has drawn in. */
        const val HIT_AT = 0.31f
        const val FLIP_AT = 0.47f
        const val RISE_AT = 0.61f
        const val EDGE_AT = 0.8f
        const val IN_AT = 0.88f
        /** Which way round the width "top first, away from us" is, for android.graphics.Camera. */
        const val TIP = 1f
        /** In seconds: the wave across the card, the flash, the stars. */
        const val WAVE_S = 0.5f
        const val FLASH_S = 0.3f
        const val STAR_S = 0.6f
        const val SPARKS = 30
        /** What the touch threw off — sparks, stars, a flash, dust on the way up: not drawn now, the beam in their place. */
        const val THROWN = false
        const val LENS_BEAM = false
        /**
         * The back face's look: the rim's own colours — chrome with its edges split into colours —
         * and NOT whatever is saved for the back's shader; and as few bands as the shader draws,
         * stirred a little (the owner, 2026-11-19: the same colours as the metal, less repetition).
         */
        val SHEET_LOOK = com.newrearui.launcher.data.MetalConfig(preset = "chromatic", repetition = 1f, angle = 60, distortion = 0.3f)
        /** The sparks of the touch: how many, how long they last (seconds), each one's way out, how far (card heights) and how big. */
        const val GLINTS = 4
        const val GLINT_S = 1.5f
        val GLINT_WAY = floatArrayOf(-2.3f, -0.6f, 0.9f, 2.7f)
        val GLINT_FAR = floatArrayOf(0.42f, 0.3f, 0.36f, 0.24f)
        val GLINT_SIZE = floatArrayOf(0.11f, 0.065f, 0.085f, 0.045f)
        val GLINT = intArrayOf(0xFF6A1BFF.toInt(), 0xFFC26BFF.toInt(), 0xFFE7C2FF.toInt(), 0xFFFFFFFF.toInt(), 0xFFC26BFF.toInt(), 0xFF8F45FF.toInt(), 0xFF6A1BFF.toInt())
        /** The beam round a border, by angle: nothing, then its tail coming up through the colours to a white head (at 300 degrees), and nothing. */
        val BEAM = intArrayOf(0x00000000, 0x005A2A9A, 0xFF5A2A9A.toInt(), 0xFF6A1BFF.toInt(), 0xFF8F45FF.toInt(), 0xFFC26BFF.toInt(), 0xFFD79BFF.toInt(), 0xFFE7C2FF.toInt(), 0xFFFFFFFF.toInt(), 0x00FFFFFF, 0x00000000)
        val BEAM_AT = floatArrayOf(0f, 0.3f, 0.45f, 0.54f, 0.62f, 0.69f, 0.75f, 0.8f, 0.833f, 0.85f, 1f)
        /** The icon's own colours: its deep violet, the app's accent, a pale of it, the rose of its glow. */
        const val VIOLET = 0xFF6A1BFF.toInt()
        val ACCENT = com.newrearui.launcher.ui.glass.Ink.ACCENT
        const val ACCENT_PALE = 0xFFE7C2FF.toInt()
        const val ROSE = 0xFFFF6BE8.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()

        /**
         * The rim, in the card's own space ([size], corners [radius]): a bead [rim] wide centred on
         * the card's edge. Across the bead a rounded profile gives a normal; what that normal
         * "sees" is a room of bright and dark bands that drifts and is stirred, read three times a
         * little apart for red, green and blue, so that the bands' edges come apart into colours.
         */
        const val METAL = """
            uniform float2 size;
            uniform float radius;
            uniform float rim;
            uniform float time;
            uniform float lit;
            uniform float2 lensA;
            uniform float2 lensB;
            uniform float lensR;

            // The nearest of the three edges, signed: the card's own, and the lenses' (their bead finer).
            float box(float2 p) {
                float2 q = abs(p - size * 0.5) - size * 0.5 + radius;
                float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;
                float a = (length(p - lensA) - lensR) * 1.5;
                float b = (length(p - lensB) - lensR) * 1.5;
                if (abs(a) < abs(d)) d = a;
                if (abs(b) < abs(d)) d = b;
                return d;
            }
            float bands(float v) {
                float f = fract(v);
                float a = smoothstep(0.0, 0.07, f) - smoothstep(0.42, 0.5, f);
                float b = smoothstep(0.62, 0.66, f) - smoothstep(0.7, 0.9, f);
                return 0.1 + 0.95 * a + 0.5 * b;
            }
            half4 main(float2 p) {
                float d = box(p);
                float u = d / (rim * 0.5);
                float cover = 1.0 - smoothstep(0.82, 1.0, abs(u));
                if (cover <= 0.0) return half4(0.0);
                float e = 1.0;
                float2 g = normalize(float2(box(p + float2(e, 0.0)) - box(p - float2(e, 0.0)), box(p + float2(0.0, e)) - box(p - float2(0.0, e))) + 1e-5);
                // the bead's normal: leaning out at its outer side, in at its inner
                float2 n = g * u;
                float2 c = (p - size * 0.5) / size.y;
                float stir = sin(c.x * 3.1 + time * 1.7) * 0.22 + sin(c.y * 4.3 - time * 1.3 + c.x * 2.0) * 0.18;
                float v = dot(n, float2(0.5, -0.86)) * 0.9 + dot(c, float2(0.8, 0.6)) * 1.5 + stir + time * 0.55;
                float spread = 0.05 + 0.05 * abs(u);
                half3 m = half3(bands(v - spread), bands(v), bands(v + spread));
                // a line of light along the bead's crown, and shade towards its sides
                float crown = exp(-pow((u + 0.25) * 3.2, 2.0));
                m = m * (0.55 + 0.45 * (1.0 - u * u)) + half3(crown * 0.55);
                // alight, the metal takes the app's violet and rose
                half3 tint = mix(half3(0.76, 0.42, 1.0), half3(1.0, 0.42, 0.91), 0.5 + 0.5 * sin(v * 3.0 + time * 2.0));
                m = mix(m, m * (0.45 + tint * 0.9) + tint * 0.12, lit * 0.7);
                return half4(clamp(m, 0.0, 1.0) * cover, cover);
            }
        """

        /** The metal by itself, for small things drawn in it (the sparks): its bands across the plane, [scale] to a band, drifting. */
        const val CHROME = """
            uniform float scale;
            uniform float time;

            float bands(float v) {
                float f = fract(v);
                float x = smoothstep(0.0, 0.07, f) - smoothstep(0.42, 0.5, f);
                float y = smoothstep(0.62, 0.66, f) - smoothstep(0.7, 0.9, f);
                return 0.25 + 0.8 * x + 0.45 * y;
            }
            half4 main(float2 p) {
                float2 c = p / scale;
                float v = dot(c, float2(0.6, 0.8)) + sin(c.x * 1.3 + time * 3.0) * 0.25 + time * 1.4;
                half3 m = half3(bands(v - 0.07), bands(v), bands(v + 0.07));
                m = mix(m, m * half3(0.9, 0.8, 1.0) + half3(0.08, 0.02, 0.12), 0.4);
                return half4(clamp(m, 0.0, 1.0), 1.0);
            }
        """

        /** The wand, a rod from [a] to [b], [half] thick each way, of the rim's metal ([METAL]): round across, the bands running along it. */
        const val ROD = """
            uniform float2 a;
            uniform float2 b;
            uniform float hw;
            uniform float time;

            float bands(float v) {
                float f = fract(v);
                float x = smoothstep(0.0, 0.07, f) - smoothstep(0.42, 0.5, f);
                float y = smoothstep(0.62, 0.66, f) - smoothstep(0.7, 0.9, f);
                return 0.1 + 0.95 * x + 0.5 * y;
            }
            half4 main(float2 p) {
                float2 ab = b - a;
                float len = length(ab);
                float2 dir = ab / max(len, 0.001);
                float along = clamp(dot(p - a, dir), 0.0, len);
                float2 off = p - (a + dir * along);
                float d = length(off);
                float cover = 1.0 - smoothstep(hw - 1.5, hw, d);
                if (cover <= 0.0) return half4(0.0);
                // across the rod, -1 to 1; rounder at its ends
                float u = (dir.x * off.y - dir.y * off.x) / hw;
                float k = along / (hw * 2.0);
                float v = u * 0.55 + k * 0.16 + sin(k * 0.9 + time * 2.2) * 0.12 + time * 0.6;
                float spread = 0.04 + 0.05 * abs(u);
                half3 m = half3(bands(v - spread), bands(v), bands(v + spread));
                float crown = exp(-pow((u + 0.3) * 3.0, 2.0));
                m = m * (0.5 + 0.5 * (1.0 - u * u)) + half3(crown * 0.6);
                m = mix(m, m * half3(0.9, 0.82, 1.0), 0.35);
                return half4(clamp(m, 0.0, 1.0) * cover, cover);
            }
        """

        /**
         * The card's picture as the wave leaves it: bent along the wave's way and split into its
         * colours where the wave is, a bright crest on the wave itself, and behind it the glass
         * alight — violet, accent and rose flowing over what is on it.
         */
        const val WAVE = """
            uniform shader content;
            uniform float2 size;
            uniform float2 center;
            uniform float front;
            uniform float amp;
            uniform float lit;
            uniform float time;

            half4 main(float2 p) {
                float2 d = p - center;
                float dist = length(d);
                float2 dir = dist > 0.001 ? d / dist : float2(0.0);
                float band = size.y * 0.17;
                float x = (dist - front) / band;
                float w = sin(x * 6.2832) * exp(-x * x * 1.5);
                float2 off = dir * w * amp;
                half4 c = content.eval(p + off);
                c.r = content.eval(p + off * 1.6).r;
                c.b = content.eval(p + off * 0.4).b;

                float behind = smoothstep(front + band * 0.4, front - band, dist) * lit;
                float2 uv = p / size;
                float f1 = 0.5 + 0.5 * sin(uv.x * 5.0 + uv.y * 3.2 + time * 3.6);
                float f2 = 0.5 + 0.5 * sin(uv.y * 4.4 - uv.x * 2.1 - time * 2.7);
                half3 violet = half3(0.42, 0.11, 1.0);
                half3 accent = half3(0.76, 0.42, 1.0);
                half3 rose = half3(1.0, 0.42, 0.91);
                half3 tint = mix(mix(violet, accent, f1), rose, f2 * 0.55);
                // a sheen that sweeps the glass
                float sheen = pow(max(0.0, sin((uv.x + uv.y * 0.6) * 3.2 - time * 4.5)), 12.0);
                c.rgb = mix(c.rgb, c.rgb * 0.42 + tint * 0.8 * c.a, behind * 0.78);
                c.rgb += half3(1.0, 0.94, 1.0) * sheen * 0.35 * behind * c.a;

                float crest = exp(-x * x * 2.6) * step(0.0, front);
                c.rgb += half3(1.0, 0.9, 1.0) * crest * 0.85 * c.a;
                return c;
            }
        """
    }

    fun release() {
        armed = false
        onDone = null
        onTurn = null
        waveContent = null
        wave = null
        picture = null
        face?.takeIf { !it.isRecycled }?.recycle()
        face = null
        faceBare?.takeIf { !it.isRecycled }?.recycle()
        faceBare = null
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }
}
