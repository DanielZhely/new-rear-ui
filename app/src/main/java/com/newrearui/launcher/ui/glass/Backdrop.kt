package com.newrearui.launcher.ui.glass

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import androidx.core.view.doOnLayout
import com.newrearui.launcher.Panel
import com.newrearui.launcher.data.ConfigStore
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.rear.ArtPlacement
import com.newrearui.launcher.rear.GlassLuminance
import java.io.File

/**
 * The wallpaper every glass control on the front screen samples.
 *
 * Built once at the window's size and held as one bitmap; its luminance grid is built
 * with it. Nothing reads pixels back per frame — a control asks the grid what is behind
 * it, which is the panel's rule (see GlassLuminance) rather than the catalog's readback.
 */
object Backdrop {
    var bitmap: Bitmap? = null; private set
    /**
     * The same bitmap as a shader, made once with it.
     *
     * Pane used to build one of these per draw — per pane, per frame, on a screen that
     * can hold a dozen. A BitmapShader is only a bitmap plus a tile mode plus a local
     * matrix, and the matrix is the only part that changes between panes, so one shader
     * with the matrix set per draw is the same picture for no allocation.
     */
    var shader: Shader? = null; private set
    var cells: FloatArray = FloatArray(GlassLuminance.SIDE * GlassLuminance.SIDE); private set
    var width = 0; private set
    var height = 0; private set
    /** Where the root view sits on screen; every sample is relative to it. */
    val origin = IntArray(2)
    private var rootRef = java.lang.ref.WeakReference<View>(null)

    /** Give the root its wallpaper background and build at its size once laid out. */
    fun install(root: View) {
        rootRef = java.lang.ref.WeakReference(root)
        root.background = BackdropDrawable()
        animate(root)
        root.doOnLayout { build(it) }
        root.addOnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) build(v)
        }
    }

    /** The image or colour changed. */
    fun rebuild(context: Context) {
        // Under ORIGINAL nothing samples this. It still ran on every background edit,
        // decoding the picture and allocating a window-sized bitmap for a view that will
        // never draw a pane — and, after a GLASS -> ORIGINAL switch, for a dead one.
        if (!UiTheme.isGlass(context)) return
        val r = rootRef.get() ?: return
        build(r)
        r.invalidate()
        invalidateGlass(r)
    }

    private fun build(root: View) {
        val w = root.width; val h = root.height
        if (w <= 0 || h <= 0) return
        root.getLocationOnScreen(origin)
        // THE SILK (see Silk): the live shader is what the root draws and what every pane
        // bends; the bitmap is a still of it, for what cannot run a shader — the
        // brightness map the ink reads, and the switch tracks. The outgoing bitmap is
        // dropped, never recycled: a draw already queued may still hold it.
        Silk.size(w, h)
        val built = Silk.still(w, h)
        bitmap = built
        shader = Silk.shader
        width = w; height = h
        cells = cellsOf(built)
    }

    /** Told every frame the silk moves — the bottom bar's glass, which is not a View. */
    val onFrame = mutableListOf<() -> Unit>()

    private var lastFrameNs = 0L
    private val frame = object : android.view.Choreographer.FrameCallback {
        override fun doFrame(nowNs: Long) {
            val r = rootRef.get() ?: return
            if (!r.isAttachedToWindow) { lastFrameNs = 0L; return }
            if (lastFrameNs != 0L) Silk.advance((nowNs - lastFrameNs) / 1e9f)
            lastFrameNs = nowNs
            r.invalidate()
            invalidateGlass(r)
            onFrame.forEach { it() }
            android.view.Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /**
     * The silk moves while the screen is up: one frame callback, stopped when the root
     * leaves the window and started again when it comes back.
     */
    private fun animate(root: View) {
        val choreographer = android.view.Choreographer.getInstance()
        choreographer.removeFrameCallback(frame)
        lastFrameNs = 0L
        if (root.isAttachedToWindow) choreographer.postFrameCallback(frame)
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                lastFrameNs = 0L
                choreographer.removeFrameCallback(frame)
                choreographer.postFrameCallback(frame)
            }
            override fun onViewDetachedFromWindow(v: View) { choreographer.removeFrameCallback(frame) }
        })
    }

    /**
     * Let go of everything: the root, the window-sized bitmap and the grid.
     *
     * This is an object, so it outlives the activity that filled it. A GLASS -> ORIGINAL
     * switch recreates the activity and nothing here would ever be asked for again, while
     * a stale root reference keeps the whole dead view tree — and its 13 MB of wallpaper — alive.
     */
    fun release() {
        android.view.Choreographer.getInstance().removeFrameCallback(frame)
        onFrame.clear()
        rootRef.clear()
        bitmap = null
        shader = null
        width = 0
        height = 0
        cells = FloatArray(GlassLuminance.SIDE * GlassLuminance.SIDE)
    }

    /**
     * A backdrop with no window behind it, for tests.
     *
     * Robolectric has no laid-out root to build from, and half of what a control does
     * only happens once [bitmap] is non-null. Leaves the fields exactly as [build] would,
     * at the origin. A member rather than an extension because the setters are private.
     */
    internal fun installForTest(bitmap: Bitmap) {
        this.bitmap = bitmap
        shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        width = bitmap.width
        height = bitmap.height
        origin[0] = 0; origin[1] = 0
        cells = cellsOf(bitmap)
    }

    /** Draw the window's wallpaper: the picture centre-cropped, or the colour as a gradient. */
    /**
     * The wallpaper is one baked-in colour, a slate blue-grey, as a soft top-to-bottom
     * gradient. It used to be the panel's own backdrop — the photograph you chose for
     * the back of the phone, centre-cropped onto the front — and that read as a cheap
     * clone of the panel rather than a surface of its own. A flat colour gives a lens
     * nothing to bend, so the gradient; dark enough that every pane's ink comes out
     * white. [config] and [image] are kept for the callers and the tests and ignored.
     */
    @Suppress("UNUSED_PARAMETER")
    fun paint(w: Int, h: Int, config: PanelConfig, image: Bitmap?): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val stops = gradientStops(SLATE)
        p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), stops[0], stops[1], Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        return out
    }

    /** The front screen's wallpaper colour: slate, blue-grey. */
    const val SLATE = 0xFF475569.toInt()

    /** Top and bottom of the flat-colour gradient. A flat colour gives a lens nothing to bend. */
    fun gradientStops(colour: Int): IntArray = intArrayOf(
        Ink.mix(colour, 0xFFFFFFFF.toInt(), 0.08f),
        Ink.mix(colour, 0xFF000000.toInt(), 0.12f),
    )

    /** Decode near the window's size, never at a photograph's own. Null if unreadable. */
    fun decodeNear(path: String, w: Int, h: Int): Bitmap? {
        if (!File(path).exists()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= w && bounds.outHeight / (sample * 2) >= h) sample *= 2
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun cellsOf(bmp: Bitmap): FloatArray {
        val side = GlassLuminance.SIDE
        val small = Bitmap.createScaledBitmap(bmp, side, side, true)
        val out = FloatArray(side * side)
        for (y in 0 until side) for (x in 0 until side) out[y * side + x] = GlassLuminance.of(small.getPixel(x, y))
        if (small !== bmp) small.recycle()
        return out
    }

    /** Mean luminance under a rectangle given in ROOT coordinates (screen minus [origin]). */
    fun luminance(left: Float, top: Float, right: Float, bottom: Float): Float {
        if (width <= 0 || height <= 0) return 0f
        return GlassLuminance.average(cells, left, top, right, bottom, width.toFloat(), height.toFloat())
    }

    private val loc = IntArray(2)

    /** Mean luminance under [view], wherever it is on screen right now. */
    fun luminanceOf(view: View): Float {
        view.getLocationOnScreen(loc)
        val l = (loc[0] - origin[0]).toFloat(); val t = (loc[1] - origin[1]).toFloat()
        return luminance(l, t, l + view.width, t + view.height)
    }

    fun meanLuminance(): Float = if (width <= 0) 0f else cells.average().toFloat()

    /**
     * Glass moving over a still wallpaper has to redraw as it moves.
     *
     * [also] is for what a scroll changes that is not a Glassy view — the headings, which
     * are plain TextViews over the wallpaper and re-ink from the cell they are over.
     */
    fun track(scroll: ViewGroup, also: (() -> Unit)? = null) {
        scroll.setOnScrollChangeListener { v, _, _, _, _ ->
            invalidateGlass(v)
            also?.invoke()
        }
    }

    fun invalidateGlass(view: View) {
        if (view is Glassy) view.invalidate()
        if (view is ViewGroup) for (i in 0 until view.childCount) invalidateGlass(view.getChildAt(i))
    }
}

/** The wallpaper as the root's background. Flat panel colour until the bitmap exists. */
class BackdropDrawable : Drawable() {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    override fun draw(canvas: Canvas) {
        val b = Backdrop.bitmap
        val live = Backdrop.shader
        when {
            b == null -> { paint.color = Panel.Palette.BG; canvas.drawRect(bounds, paint) }
            // The silk, live, in the root's own coordinates: panes move the shared shader
            // to their place as they draw, so it is put back here first.
            live != null && canvas.isHardwareAccelerated -> {
                live.setLocalMatrix(null)
                paint.shader = live
                canvas.drawRect(bounds, paint)
                paint.shader = null
            }
            else -> canvas.drawBitmap(b, bounds.left.toFloat(), bounds.top.toFloat(), paint)
        }
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.OPAQUE
}
