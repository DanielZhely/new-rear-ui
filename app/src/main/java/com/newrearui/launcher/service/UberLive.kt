package com.newrearui.launcher.service

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView

/**
 * UBER'S RIDE, READ OUT OF ITS OWN DRAWING (the owner, 2026-11-13: "why does uber show in more
 * notifications instead?"). Its notification says nothing Android can read but a title and a
 * line: no progress, no timer, no category, not promoted as live. The bar with the little car on
 * it, the driver's face, the plate and the car's name are views in a layout of Uber's own — so
 * that layout is built here, off screen, and they are taken from it by the names Uber gave them.
 *
 * Those names are Uber's to change. Any that is gone is simply not read: the card is then the
 * title and the line, as any other app's.
 */
internal object UberLive {
    const val PKG = "com.ubercab"
    private const val TRIP_CHANNEL = "trip_take_ride_channels"

    /** The width the layout is built at, in pixels: a phone's, as Uber drew it for. */
    private const val WIDTH = 1080

    class Ride(
        /** How far along, 0..1, or below 0 for none shown. */
        val progress: Float,
        /** Still looking for a driver: Uber's bar is then its running green one. */
        val searching: Boolean,
        /** The plate and the car, or empty before there is a driver. */
        val car: String,
        val picture: Icon?,
        val tracker: Icon?,
    )

    /** Whether a notification from [pkg] on [channel] is the ride's. */
    fun isRide(pkg: String, channel: String?) = pkg == PKG && channel == TRIP_CHANNEL

    /** How far along, from the widths of the bar's done and undone parts; below 0 with no bar. */
    fun progress(done: Int, undone: Int): Float =
        if (done < 0 || undone < 0 || done + undone <= 0) -1f else done.toFloat() / (done + undone)

    /** "B412BKR · White Volkswagen ID.5 Pro", or whichever of the two there is. */
    fun car(plate: String?, model: String?): String =
        listOfNotNull(plate?.trim()?.ifBlank { null }, model?.trim()?.ifBlank { null }).joinToString(" · ")

    /**
     * [bmp] without the empty room round what is drawn in it. Uber's car is drawn at the right of
     * a view two and a half times as wide as it is tall, the rest of it clear for the driver's
     * face to stand on: taken whole, the card kept all that width for it and left the words none.
     */
    private fun trimmed(bmp: Bitmap): Bitmap {
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        var l = w; var t = h; var r = -1; var b = -1
        for (y in 0 until h) for (x in 0 until w) if (px[y * w + x] ushr 24 > 24) {
            if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
        }
        if (r < l || b < t || (l == 0 && t == 0 && r == w - 1 && b == h - 1)) return bmp
        val cropped = Bitmap.createBitmap(bmp, l, t, r - l + 1, b - t + 1)
        if (!bmp.isRecycled) bmp.recycle()
        return cropped
    }

    /**
     * [car] with [driver]'s face on its bottom left corner (the owner, 2026-11-16): half the
     * car's height, half of it over the car and half past its side, a little below its foot.
     */
    private fun withDriver(car: Bitmap, driver: Bitmap): Bitmap {
        val d = car.height * DRIVER_SIZE
        val out = Bitmap.createBitmap((car.width + d / 2f).toInt(), (car.height + d * DRIVER_DROP).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawBitmap(car, d / 2f, 0f, null)
        val left = 0f
        val top = out.height - d
        c.drawBitmap(driver, null, android.graphics.RectF(left, top, left + d, top + d), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG))
        return out
    }
    private const val DRIVER_SIZE = 0.5f
    private const val DRIVER_DROP = 0.12f

    fun read(context: Context, n: Notification): Ride? = runCatching {
        @Suppress("DEPRECATION")
        val views = n.bigContentView ?: n.contentView ?: return null
        val root = views.apply(context, FrameLayout(context))
        root.measure(
            View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        root.layout(0, 0, WIDTH, root.measuredHeight.coerceIn(1, 3000))
        val named = HashMap<String, View>()
        fun walk(v: View, shown: Boolean) {
            val here = shown && v.visibility == View.VISIBLE
            val name = runCatching { v.resources.getResourceEntryName(v.id) }.getOrNull()
            if (name != null && here && v.width > 0 && v.height > 0) named.putIfAbsent(name, v)
            (v as? ViewGroup)?.let { g -> for (i in 0 until g.childCount) walk(g.getChildAt(i), here) }
        }
        walk(root, true)
        fun text(name: String) = (named[name] as? TextView)?.text?.toString()
        fun drawn(vararg names: String): Bitmap? = names.firstNotNullOfOrNull { name ->
            val v = named[name] as? ImageView ?: return@firstNotNullOfOrNull null
            if (v.drawable == null) return@firstNotNullOfOrNull null
            val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bmp))
            trimmed(bmp)
        }
        fun picture(vararg names: String): Icon? = drawn(*names)?.let { Icon.createWithBitmap(it) }
        val car = drawn("ub__ooa_element_expanded_vehicle_image", "ub__ooa_element_collapsed_vehicle_image")
        val driver = drawn("ub__ooa_element_expanded_driver_image", "ub__ooa_element_collapsed_driver_image")
        val combinedBmp = if (car != null && driver != null) {
            try {
                withDriver(car, driver)
            } finally {
                if (!car.isRecycled) car.recycle()
                if (!driver.isRecycled) driver.recycle()
            }
        } else {
            car ?: driver
        }
        Ride(
            progress = progress(named["progress_bar_filled"]?.width ?: -1, named["progress_bar_not_filled"]?.width ?: -1),
            searching = "green_progress_top" in named || "green_progress_bottom" in named,
            car = car(text("ub__ooa_element_expanded_vehicle_plate"), text("ub__ooa_element_expanded_vehicle_model")),
            // The car with the driver on its bottom left corner, or whichever of the two Uber sends.
            picture = combinedBmp?.let { Icon.createWithBitmap(it) },
            tracker = picture("progress_bar_indicator"),
        )
    }.getOrNull()
}
