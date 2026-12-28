package com.newrearui.launcher.rear

import android.graphics.RectF
import com.newrearui.launcher.Panel
import com.newrearui.launcher.data.PortalGrid
import kotlin.math.ceil

/**
 * The App Portal's sheet: the pinned apps as a grid of icons, a page at a time, and —
 * while a guest app is up — its three actions above them, and under them, one scroll
 * further, the guest's DPI slider. It comes over the whole blurred rear — our panel or the
 * guest, live — as the pull opens it; the shell's RearUserService and ShellSheet own the
 * pull and the blur, SheetMotion where it rests ([detents]), this owns where things are on
 * the sheet, and PortalSheetPainter paints them.
 *
 * ONE AXIS, in pixels of finger travel (SheetMotion): 0 shut, [OPEN] open — the pull's
 * travel, over which the blur, the dim and the contents come in ([progress]) — and with a
 * guest, [REVEALED]: the open sheet's contents scrolled up by [STRIP] ([scroll]), a scroll
 * breakpoint, bringing the slider's row in from under the bottom edge. Everything here is
 * laid out in the sheet's own content space: the panel at scroll 0, the slider's row just
 * below it.
 *
 * Laid out right of the lens column — this rear's, in panel units (RearGeometry.cutoutUnits:
 * 296 on the 17 Pro, left of that on a Pro Max, whose lenses keep their pixels), passed in,
 * never assumed — as plain numbers: the layout and the hit tests are unit-tested, the drawing
 * is checked on the phone.
 */
object PortalSheet {

    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val centerX get() = (left + right) / 2
        val centerY get() = (top + bottom) / 2
        val width get() = right - left
        val height get() = bottom - top
        fun contains(x: Float, y: Float) = x in left..right && y in top..bottom
        fun intersects(o: Box) = left < o.right && o.left < right && top < o.bottom && o.top < bottom
        fun rect() = RectF(left, top, right, bottom)
    }

    sealed interface Hit {
        /** App [index] of all the pinned apps (not of its page). */
        data class App(val index: Int) : Hit
        /** 0 Panel or Resume, 1 Front, 2 Close. */
        data class Button(val index: Int) : Hit
        /** Page [index]'s dot under the grid. */
        data class Page(val index: Int) : Hit
        /** The DPI slider's track, the thumb with it: the value under the finger. */
        data object Slider : Hit
        /** The slider's value: a tap there is Default. */
        data object SliderValue : Hit
        /** The width slider's track, the thumb with it. */
        data object Width : Hit
        /** The width's value: a tap there is the whole width. */
        data object WidthValue : Hit
        data class Rotation(val turns: Int) : Hit
        /** "Keep right of the cameras", its whole row: a tap switches it. */
        data object Toggle : Hit
        /**
         * On the sheet, but on none of its controls — the slider's row off it, the dots' row off
         * its dots: nothing, and the sheet stays.
         */
        data object Blank : Hit
        /** Off the sheet's boxes — above it, or between them: the sheet shuts. */
        data object Outside : Hit
    }

    /** The most apps the sheet takes, on as many pages as the grid needs: as many as the front lets be pinned. */
    const val MAX_APPS = com.newrearui.launcher.data.PortalApps.MAX

    /** The panel's height: where the content above the slider's row ends. */
    const val FULL = Panel.HEIGHT * 1f

    /** Open: the pull's whole travel, as the control centre's. */
    const val OPEN = PortalPull.TRAVEL

    /**
     * The slider's row's height with a margin round it, under it the width slider's, and under
     * that the switch's row ("Keep right of the cameras"). How far the open sheet scrolls is the
     * three together.
     */
    const val SLIDER_ROW = 88f
    const val WIDTH_ROW = 72f
    const val TOGGLE_ROW = 72f
    const val ROTATION_ROW = 80f
    const val STRIP = SLIDER_ROW + WIDTH_ROW + TOGGLE_ROW + ROTATION_ROW

    /** Open and scrolled to the slider. */
    const val REVEALED = OPEN + STRIP

    /**
     * Where the sheet can rest, lowest first: shut and open; with a guest — on top or behind
     * the panel, since its DPI is applied either way while it is the guest — scrolled to
     * the slider too. Without one an up-swipe on the open sheet does nothing.
     */
    fun detents(guestOnTop: Boolean?): List<Float> = if (guestOnTop != null) listOf(0f, OPEN, REVEALED) else listOf(0f, OPEN)

    /** How far open at [position], 0 to 1: the blur, the dim and the contents' arrival follow it. */
    fun progress(position: Float): Float = (position / OPEN).coerceIn(0f, 1f)

    /** How far the open sheet's contents are scrolled up at [position], 0 to [STRIP]. */
    fun scroll(position: Float): Float = (position - OPEN).coerceIn(0f, STRIP)

    private const val GAP = 12f
    private const val BUTTON_H = 64f
    /** The contents start this far right of the lens column. */
    const val LENS_GAP = 24f
    /**
     * Where the contents end: four cells of 120 from the 17 Pro's lenses as the portal was
     * born, at 836, clear of Xiaomi's Back strip (x ≥ 842). Fixed: on a rear whose lenses end
     * further left the contents start further left, and are that much wider.
     */
    private const val RIGHT = 296f + LENS_GAP + 4 * 120f + 3 * GAP
    private const val PAD_TOP = 24f
    private const val PAD_BOTTOM = 8f
    /** The page dots' band under the grid. Kept whether or not there are pages, so the cells do not jump. */
    const val DOTS_H = 20f
    /**
     * The dots' row is this tall for a finger, and reaches this far past its end dots: a
     * dot is tiny, and a near miss must not shut the sheet. Within it the nearest dot is
     * hit; the rest of the row is [Hit.Blank].
     */
    const val DOTS_HIT_H = 44f
    private const val DOTS_REACH = 22f
    /** Bigger cells than this read as a toy: a 2 × 2 grid stops here. */
    const val CELL_MAX = 168f
    /** An icon is this much of its cell's side; its name sits under it. */
    const val ICON_SCALE = 0.68f
    /** Without names, an icon fills its cell but this much of its side on each side. */
    const val ICON_MARGIN = 0.08f
    private const val CELL_PAD = 0.08f


    /** The slider's row, in the middle of its strip. */
    private const val ROW_H = 56f
    const val SLIDER_ICON = 40f
    private const val VALUE_W = 112f
    /**
     * The thumb: the front's glass slider's 40 × 24 pill (GlassSlider), at the rear's
     * size. It may stand half of itself past the track's ends, so its hit does too.
     */
    const val THUMB = 48f
    const val THUMB_H = 28f
    private const val ROW_GAP = 16f

    /** The slider's row: the guest's icon, the track, and the value. */
    data class Slider(val icon: Box, val track: Box, val value: Box)

    /** The switch's row, its whole [row] a finger's, and where the [knob]'s track stands in it. */
    data class Toggle(val row: Box, val knob: Box)

    /** The switch's words, as the owner asked for them. */
    const val TOGGLE_LABEL = "Keep right of the cameras"
    const val TOGGLE_W = 64f
    const val TOGGLE_H = 32f

    /**
     * One sheet's boxes, in its content space: the guest's three [buttons] (none without a
     * guest), one page's [slots] (the same on every page), the [dots] under the grid (none
     * for one page) and the row a finger finds them in ([dotsRow]), and below the panel's
     * bottom the [slider] (only with a guest). [left]: where the contents start, right of the
     * lenses; [pageStride] from one page to the next.
     */
    class Layout(
        val left: Float,
        val pageStride: Float,
        val count: Int,
        val buttons: List<Box>,
        val slots: List<Box>,
        val pages: Int,
        val dots: List<Box>,
        val dotsRow: Box?,
        val slider: Slider?,
        /** Under the slider, with it: the app's width (GuestWidth). */
        val width: Slider?,
        /** Under the width, with it. */
        val toggle: Toggle?,
        /** Where an empty sheet's words stand. */
        val emptyX: Float,
        val emptyY: Float,
        val rows: Int = 1,
        val cols: Int = 1,
        val pinnedCount: Int = 0,
        val pinnedCols: Int = 0,
        /** X coordinate of the vertical separator between pinned and unpinned columns on page 0. */
        val separatorX: Float? = null,
    ) {
        /** Clockwise quarter turns, in the same order as the front app settings. */
        val rotations: List<Box> = if (slider == null) emptyList() else {
            val w = (RIGHT - left - 3 * GAP) / 4
            val y = FULL + STRIP - ROTATION_ROW + (ROTATION_ROW - ROW_H) / 2
            List(4) { i ->
                val x = left + i * (w + GAP)
                Box(x, y, x + w, y + ROW_H)
            }
        }
        val perPage: Int get() = slots.size

        /** Where pages fade out at the left: [EdgeFade.BAND] past the contents' start (see [PAGES_RIGHT]). */
        val pagesLeft: Float get() = left - EdgeFade.BAND

        /** The app in [slot] of [page], or -1 for an empty slot. */
        fun appAt(page: Int, slot: Int): Int {
            if (slot !in slots.indices || page !in 0 until pages) return -1
            if (pinnedCols <= 0) return (page * perPage + slot).takeIf { it < count } ?: -1
            val row = slot / cols
            val globalCol = page * cols + (slot % cols)
            return if (globalCol < pinnedCols) {
                (globalCol * rows + row).takeIf { it < pinnedCount } ?: -1
            } else {
                val idx = pinnedCount + (globalCol - pinnedCols) * rows + row
                idx.takeIf { it < count } ?: -1
            }
        }
    }

    /**
     * The sheet's boxes for [count] pinned apps (no more than [MAX_APPS]) in [grid], with
     * the guest as the sheet shows it: [guestOnTop] null none, else the buttons, and the
     * slider's row under the panel; right of the rear's lenses, which end at [lensRight] in
     * panel units (RearGeometry.cutoutUnits).
     *
     * The cells are square and as big as the room under the buttons allows — the fewer
     * there are a page, the bigger, up to [CELL_MAX] — and centred in it.
     */
    fun layout(grid: PortalGrid, count: Int, guestOnTop: Boolean?, lensRight: Float, pinnedCount: Int = 0): Layout {
        val n = count.coerceIn(0, MAX_APPS)
        val pinned = pinnedCount.coerceIn(0, n)
        val left = lensRight + LENS_GAP
        val gridWidth = RIGHT - left
        val withGuest = guestOnTop != null
        val top = PAD_TOP + if (withGuest) BUTTON_H + GAP else 0f
        val bottom = FULL - PAD_BOTTOM - DOTS_H
        val (rows, cols) = grid.rows to grid.columns
        val cell = minOf(
            (gridWidth - (cols - 1) * GAP) / cols,
            (bottom - top - (rows - 1) * GAP) / rows,
            CELL_MAX,
        )
        val w = cols * cell + (cols - 1) * GAP
        val h = rows * cell + (rows - 1) * GAP
        // Match the first top button when guest controls are visible; center otherwise.
        val l0 = if (withGuest) {
            left
        } else {
            val normalCell = minOf(
                (gridWidth - (cols - 1) * GAP) / cols,
                (bottom - PAD_TOP - (rows - 1) * GAP) / rows,
                CELL_MAX,
            )
            val normalWidth = cols * normalCell + (cols - 1) * GAP
            left + (gridWidth - normalWidth) / 2
        }
        val t0 = top + (bottom - top - h) / 2
        val slots = (0 until rows * cols).map { i ->
            val l = l0 + (i % cols) * (cell + GAP)
            val t = t0 + (i / cols) * (cell + GAP)
            Box(l, t, l + cell, t + cell)
        }
        val pageStride = w + GAP
        val pinnedCols = if (pinned in 1 until n) ceil(pinned / rows.toFloat()).toInt() else 0
        val pages = if (pinnedCols > 0) {
            val totalCols = pinnedCols + ceil((n - pinned) / rows.toFloat()).toInt()
            maxOf(1, ceil(totalCols / cols.toFloat()).toInt())
        } else {
            maxOf(1, ceil(n / grid.perPage.toFloat()).toInt())
        }
        val separatorX = if (pinnedCols > 0) l0 + pinnedCols * (cell + GAP) - GAP / 2f else null
        val centerX = (left + RIGHT) / 2
        // NO DOTS (the owner, 2026-11-10): a dot a page said which page was up and took a tap to
        // go to it, while the apps turned a page at a time. They scroll now and stop anywhere
        // (SheetPager), so there is no page to name. Their band under the grid stays empty, so
        // the cells are the size they were.
        val dots = emptyList<Box>()
        val dotsRow: Box? = null
        return Layout(
            // A page's own width and one gap: the columns run on evenly from page to page,
            // so the apps scroll as one row of columns with no page to stop on (SheetPager).
            left = left, pageStride = pageStride,
            count = n,
            buttons = if (withGuest) buttons(left) else emptyList(),
            slots = slots, pages = pages, dots = dots, dotsRow = dotsRow,
            slider = if (withGuest) slider(left, FULL + (SLIDER_ROW - ROW_H) / 2) else null,
            width = if (withGuest) slider(left, FULL + SLIDER_ROW + (WIDTH_ROW - ROW_H) / 2) else null,
            toggle = if (withGuest) toggle(left) else null,
            emptyX = centerX, emptyY = (top + bottom) / 2,
            rows = rows, cols = cols,
            pinnedCount = pinned, pinnedCols = pinnedCols, separatorX = separatorX,
        )
    }

    private fun buttons(left: Float): List<Box> {
        val w = (RIGHT - left - 2 * GAP) / 3
        return (0 until 3).map { i ->
            val l = left + i * (w + GAP)
            Box(l, PAD_TOP, l + w, PAD_TOP + BUTTON_H)
        }
    }

    /** A slider's row with its top at [top]: an icon, the track, and the value. */
    private fun slider(left: Float, top: Float): Slider {
        val bottom = top + ROW_H
        val iconTop = top + (ROW_H - SLIDER_ICON) / 2
        val icon = Box(left, iconTop, left + SLIDER_ICON, iconTop + SLIDER_ICON)
        val value = Box(RIGHT - VALUE_W, top, RIGHT, bottom)
        // The thumb's half past each end stays clear of the icon and the value.
        val track = Box(icon.right + ROW_GAP + THUMB / 2, top, value.left - ROW_GAP - THUMB / 2, bottom)
        return Slider(icon, track, value)
    }

    private fun toggle(left: Float): Toggle {
        val top = FULL + SLIDER_ROW + WIDTH_ROW + (TOGGLE_ROW - ROW_H) / 2
        val row = Box(left, top, RIGHT, top + ROW_H)
        val knobTop = row.centerY - TOGGLE_H / 2
        val knobRight = RIGHT - BUTTON_PAD
        return Toggle(row, Box(knobRight - TOGGLE_W, knobTop, knobRight, knobTop + TOGGLE_H))
    }

    /**
     * Where an icon goes in its cell [c]: with [names], [ICON_SCALE] of it, centred across,
     * near its top, its name under it; without, grown into the name's room — the cell but
     * [ICON_MARGIN] round it, centred. Either way the whole cell is the app's to a finger.
     */
    fun icon(c: Box, names: Boolean = true): Box = icon(c, if (names) 1f else 0f)

    /** Interpolated icon bounds between no-names (`0f`) and with-names (`1f`). */
    fun icon(c: Box, namesFraction: Float): Box {
        val t = namesFraction.coerceIn(0f, 1f)
        val m = c.width * ICON_MARGIN
        val s0 = c.width - 2f * m
        val l0 = c.left + m
        val t0 = c.top + m
        val s1 = c.width * ICON_SCALE
        val l1 = c.centerX - s1 / 2f
        val t1 = c.top + c.height * CELL_PAD
        val s = s0 + (s1 - s0) * t
        val l = l0 + (l1 - l0) * t
        val top = t0 + (t1 - t0) * t
        return Box(l, top, l + s, top + s)
    }

    /** Where a cell's name stands: its baseline, near the cell's bottom. */
    fun nameBaseline(c: Box): Float = c.bottom - c.height * CELL_PAD

    /**
     * What a finger at [x], [y] on the screen is on, for the open sheet at rest scrolled by
     * [scroll] (0, or [STRIP] at the slider) showing [page]. Callers must ignore taps until
     * the sheet has settled: the painter moves everything with it.
     *
     * The slider's row, when it is in, is the slider's whole height: its track (the thumb's
     * overhang with it), its value, or nothing; the row under it is the switch's. Over the rest: the buttons, the page's
     * apps, then the dots' row — the nearest dot within reach, else nothing; anything else
     * is [Hit.Outside], and a tap there shuts the sheet.
     */
    fun hit(l: Layout, x: Float, y: Float, scroll: Float, page: Int): Hit = hit(l, x, y, scroll, page.toFloat())

    /**
     * [hit] with the apps scrolled to [page] in pages, anywhere between two (SheetPager.position):
     * each page's cells stand its stride on from the last, and only what shows between the
     * sides' fades is there to tap.
     */
    fun hit(l: Layout, x: Float, y: Float, scroll: Float, page: Float): Hit {
        val cy = y + scroll
        l.slider?.let { s ->
            if (cy >= FULL) return when {
                cy >= FULL + STRIP - ROTATION_ROW -> {
                    val i = l.rotations.indexOfFirst { it.contains(x, cy) }
                    if (i >= 0) Hit.Rotation(i) else Hit.Blank
                }
                cy >= FULL + SLIDER_ROW + WIDTH_ROW -> if (x in (l.toggle?.row?.left ?: 0f)..(l.toggle?.row?.right ?: 0f)) Hit.Toggle else Hit.Blank
                cy >= FULL + SLIDER_ROW -> l.width?.let { w ->
                    when {
                        x in w.value.left..w.value.right -> Hit.WidthValue
                        x in (w.track.left - THUMB / 2)..(w.track.right + THUMB / 2) -> Hit.Width
                        else -> Hit.Blank
                    }
                } ?: Hit.Blank
                x in s.value.left..s.value.right -> Hit.SliderValue
                x in (s.track.left - THUMB / 2)..(s.track.right + THUMB / 2) -> Hit.Slider
                else -> Hit.Blank
            }
        }
        l.buttons.forEachIndexed { i, b -> if (b.contains(x, cy)) return Hit.Button(i) }
        // As far out as the apps show: scrolled, a column stands in the sides' fade, left of where
        // the contents start, whole enough to tap — and a tap there was taken as outside the
        // grid and shut the sheet (found shooting the 1.2.0 stills, 2026-11-10).
        if (x in l.pagesLeft..PAGES_RIGHT) {
            val first = kotlin.math.floor(page).toInt()
            for (p in first - 1..first + 2) {
                if (p !in 0 until l.pages) continue
                val dx = (p - page) * l.pageStride
                l.slots.forEachIndexed { slot, c ->
                    if (c.contains(x - dx, cy)) l.appAt(p, slot).takeIf { it >= 0 }?.let { return Hit.App(it) }
                }
            }
        }
        // On a cell's place with no app in it: nothing there, as outside the grid.
        if (l.slots.any { it.contains(x, cy) }) return Hit.Outside
        l.dotsRow?.let { row ->
            if (!row.contains(x, cy)) return@let
            val nearest = l.dots.indices.minBy { kotlin.math.abs(l.dots[it].centerX - x) }
            return if (kotlin.math.abs(l.dots[nearest].centerX - x) <= DOTS_REACH) Hit.Page(nearest) else Hit.Blank
        }
        return Hit.Outside
    }

    /** Whether [x] is on the slider's thumb, standing at [dpi] on [track]: a tap there changes nothing. */
    fun onThumb(track: Box, dpi: Int, x: Float): Boolean = kotlin.math.abs(x - sliderX(track, dpi)) <= THUMB / 2

    /** What a sideways drag moves: the DPI slider, the width slider, the pages, or nothing. */
    enum class Swipe { NONE, SLIDER, WIDTH, PAGES }

    /**
     * A sideways drag that landed at [y] on the open sheet at rest scrolled by [scroll]: on
     * the slider's row it is the slider's (it moves the thumb by as much as the finger
     * moves, from where the thumb was — no jump to the finger), on the switch's row nothing,
     * anywhere above them with more than one page it turns the page.
     */
    fun swipe(l: Layout, y: Float, scroll: Float): Swipe = when {
        y + scroll >= FULL + SLIDER_ROW + WIDTH_ROW -> Swipe.NONE
        l.width != null && y + scroll >= FULL + SLIDER_ROW -> Swipe.WIDTH
        l.slider != null && y + scroll >= FULL -> Swipe.SLIDER
        l.pages > 1 && y + scroll < FULL -> Swipe.PAGES
        else -> Swipe.NONE
    }

    // -- the DPI slider --------------------------------------------------------------------

    /** The DPI at [x] on [track]: RearDensity's range across it, in its steps, held at its ends. */
    fun sliderDpi(track: Box, x: Float): Int {
        val t = ((x - track.left) / track.width).coerceIn(0f, 1f)
        return RearDensity.clamp(Math.round(RearDensity.MIN + t * (RearDensity.MAX - RearDensity.MIN)))
    }

    /** Where [dpi]'s thumb centre stands on [track]. */
    fun sliderX(track: Box, dpi: Int): Float =
        track.left + (RearDensity.clamp(dpi) - RearDensity.MIN) / (RearDensity.MAX - RearDensity.MIN).toFloat() * track.width

    /** The DPI after a drag of [dx] that began with the thumb at [from]. */
    fun sliderDrag(track: Box, from: Int, dx: Float): Int = sliderDpi(track, sliderX(track, from) + dx)

    // -- the width slider -------------------------------------------------------------------

    /** The width at [x] on [track] (null: the whole), for [rear]: GuestWidth's range across it. */
    fun widthAt(track: Box, rear: RearGeometry, x: Float): Int? =
        GuestWidth.at(rear, (x - track.left) / track.width)

    /** Where [w]'s thumb centre stands on [track]. */
    fun widthX(track: Box, rear: RearGeometry, w: Int?): Float = track.left + GuestWidth.fraction(rear, w) * track.width

    /** The width after a drag of [dx] that began with the thumb at [from]. */
    fun widthDrag(track: Box, rear: RearGeometry, from: Int?, dx: Float): Int? = widthAt(track, rear, widthX(track, rear, from) + dx)

    /**
     * What the slider's value says: the number being dragged to, or the app's own, or
     * "Default" for an app without one (the thumb then stands at the display's own).
     */
    fun sliderLabel(dragged: Int?, own: Int?): String = (dragged ?: own)?.let { "$it dpi" } ?: "Default"

    // -- the lock's keypad ---------------------------------------------------------------------
    //
    // While the phone is locked the sheet is the back's lock (BackLock): one small line of words at
    // the top — what to do, the dots typed, or what went wrong — and under it, from the lenses to
    // the edge, the keys: round, a phone's three by four, spread over all of it.

    /**
     * The keypad's keys (1–9, then back, 0, enter), each a rounded pill, and the line at the top:
     * [titleY] its baseline (the dots' and the message's too), centred on [centerX] between
     * [infoLeft] and [infoRight] — the room the keys below have.
     */
    data class Keypad(
        val keys: List<Box>, val titleY: Float, val dotsY: Float, val messageY: Float, val centerX: Float,
        val infoLeft: Float, val infoRight: Float, val cornerRadiusX: Float, val cornerRadiusY: Float,
        val lockClose: Box = lockCloseButton(Panel.CUTOUT_RIGHT.toFloat()),
    ) {
        /** The scanner's manual-entry button. The same geometry drives drawing and touch. */
        val faceKey: Box = run {
            val ry = 49f
            val rx = ry * lockClose.width / lockClose.height
            val cy = Panel.HEIGHT - 115f
            Box(centerX - rx, cy - ry, centerX + rx, cy + ry)
        }

        fun faceKeyHit(x: Float, y: Float): Boolean {
            val dx = (x - faceKey.centerX) / (faceKey.width * 0.72f)
            val dy = (y - faceKey.centerY) / (faceKey.height * 0.72f)
            return dx * dx + dy * dy <= 1f
        }
    }

    const val KEY_BACK = 9
    const val KEY_ZERO = 10
    const val KEY_OK = 11
    private const val LOCK_CLOSE_R = 36f
    private const val LOCK_CLOSE_INSET = 20f
    private const val LOCK_CLOSE_HIT_R = 54f
    private const val KEY_SPACING = 14f
    private const val KEY_WIDTH_TO_HEIGHT = 1.5f
    private const val KEY_PAD = 12f
    private const val KEYPAD_SHIFT_X = 8f
    /** The line at the top: its baseline, and where the keys start under it. */
    private const val LINE_Y = 30f
    private const val KEYS_TOP = 46f
    private const val KEYS_BOTTOM = Panel.HEIGHT - KEYS_TOP

    /** Circular dismiss X button centered in the middle-left gap between the two rear camera lenses. */
    fun lockCloseButton(lensRight: Float, aspect: Float = 1f): Box {
        val r = LOCK_CLOSE_R
        val rx = r * aspect.coerceAtLeast(0.5f)
        val cx = (lensRight - LOCK_CLOSE_INSET).coerceAtLeast(rx + 6f)
        val cy = Panel.HEIGHT * 0.5f
        return Box(cx - rx, cy - r, cx + rx, cy + r)
    }

    /** True when a finger lands on or near [k]'s middle-left lock dismiss circle. */
    fun isLockCloseHit(k: Keypad, x: Float, y: Float): Boolean {
        val b = k.lockClose
        val aspectScale = (b.width * 0.5f / LOCK_CLOSE_R).coerceAtLeast(0.5f)
        val dx = (x - b.centerX) / aspectScale
        val dy = y - b.centerY
        return dx * dx + dy * dy <= LOCK_CLOSE_HIT_R * LOCK_CLOSE_HIT_R
    }

    /** Where the lock's keys or dots go: from the lenses' gap to the edge, under the line. */
    fun lockArea(lensRight: Float) = Box(lensRight + LENS_GAP, KEYS_TOP, Panel.WIDTH - KEY_PAD, Panel.HEIGHT - KEY_PAD)

    /** PIN keypad area: its right margin matches its bottom margin; the camera-side margin is ignored. */
    fun keypadArea(lensRight: Float) = Box(
        lockArea(lensRight).left + KEYPAD_SHIFT_X,
        KEYS_TOP,
        Panel.WIDTH - KEYS_TOP + KEYPAD_SHIFT_X,
        KEYS_BOTTOM,
    )

    /**
     * The keypad right of lenses ending at [lensRight], in panel units. [aspect]: the rear's real
     * pixels down over across per panel unit (RearGeometry.fitY / fitX), so the pills stay the
     * same physical proportions across rear-display models.
     */
    fun keypad(
        lensRight: Float,
        aspect: Float = 1f,
        screenCornerX: Float = 97f,
        screenCornerY: Float = 97f,
    ): Keypad {
        val a = keypadArea(lensRight)
        // As big as the height allows, with the three columns spread across the usable width.
        val d = (a.height - 3 * KEY_SPACING) / 4
        val columnPitch = a.width / 3f
        val dw = minOf(d * aspect * KEY_WIDTH_TO_HEIGHT, columnPitch - KEY_SPACING * 2 * aspect)
        val left = a.left + (columnPitch - dw) / 2f
        val keys = (0 until 12).map { i ->
            val l = left + (i % 3) * columnPitch
            val t = a.top + (i / 3) * (d + KEY_SPACING)
            Box(l, t, l + dw, t + d)
        }
        return Keypad(
            keys, titleY = LINE_Y, dotsY = LINE_Y - 6f, messageY = LINE_Y, centerX = a.centerX,
            infoLeft = a.left, infoRight = a.right, cornerRadiusX = screenCornerX, cornerRadiusY = screenCornerY,
            lockClose = lockCloseButton(lensRight, aspect),
        )
    }

    /** The nearest key in the usable keypad grid; hit targets fill the gaps between the drawn keys. */
    fun keyAt(k: Keypad, x: Float, y: Float, lensRight: Float = Panel.CUTOUT_RIGHT.toFloat()): Int {
        val area = keypadArea(lensRight)
        if (x !in area.left..area.right) return -1
        val rows = (0 until 4).map { row -> k.keys[row * 3].centerY }
        val row = rows.indices.minByOrNull { kotlin.math.abs(rows[it] - y) } ?: return -1
        if (y !in KEYS_TOP.toFloat()..KEYS_BOTTOM.toFloat()) return -1
        val col = (0 until 3).minByOrNull { column -> kotlin.math.abs(k.keys[row * 3 + column].centerX - x) } ?: return -1
        return row * 3 + col
    }

    /** What key [i] types: its digit, or null for back and enter. */
    fun keyDigit(i: Int): Char? = when (i) {
        in 0..8 -> '1' + i
        KEY_ZERO -> '0'
        else -> null
    }

    // -- the lock's pattern -----------------------------------------------------------------
    //
    // A pattern lock's nine dots, spread over the room the keypad's keys have, numbered 1 to 9 as
    // the lock settings service reads them.

    /**
     * The nine dots' centres, how far from one a finger catches it (down; across it is [aspect]
     * times that, as round on the glass — see [keypad]), and the room they stand in.
     */
    data class PatternGrid(val centers: List<Pair<Float, Float>>, val reach: Float, val square: Box, val aspect: Float = 1f)

    fun patternGrid(lensRight: Float, aspect: Float = 1f): PatternGrid {
        val a = lockArea(lensRight)
        val cellW = a.width / 3
        val cellH = a.height / 3
        val centers = (0 until 9).map { i -> a.left + cellW * (i % 3 + 0.5f) to a.top + cellH * (i / 3 + 0.5f) }
        return PatternGrid(centers, reach = minOf(cellW / aspect, cellH) * 0.36f, square = a, aspect = aspect)
    }

    /** The dot a finger at [x], [y] is on; -1 for none. Round on the glass, so an oval in panel units. */
    fun cellAt(g: PatternGrid, x: Float, y: Float): Int = g.centers.indexOfFirst { (cx, cy) ->
        val ax = (x - cx) / g.aspect
        ax * ax + (y - cy) * (y - cy) <= g.reach * g.reach
    }

    /**
     * [cells] with [next] joined on, as Android's pattern lock joins it: a dot already in is not
     * taken again, and a dot passed straight over on the way (the middle of a row, a column or a
     * diagonal) is taken first.
     */
    fun patternAdd(cells: List<Int>, next: Int): List<Int> {
        if (next in cells) return cells
        val last = cells.lastOrNull() ?: return listOf(next)
        val (r0, c0) = last / 3 to last % 3
        val (r1, c1) = next / 3 to next % 3
        val out = cells.toMutableList()
        if ((r0 + r1) % 2 == 0 && (c0 + c1) % 2 == 0) {
            val mid = (r0 + r1) / 2 * 3 + (c0 + c1) / 2
            if (mid != last && mid != next && mid !in out) out += mid
        }
        out += next
        return out
    }

    /** A pattern as the lock settings service takes it: its dots' numbers, 1 to 9, in order. */
    fun patternCode(cells: List<Int>): String = cells.joinToString("") { (it + 1).toString() }

    // -- the lock's keyboard ------------------------------------------------------------------
    //
    // A password lock's keyboard, across the whole width right of the lenses under the line at the
    // top: letters (shift for capitals), and a page of digits and symbols.

    enum class KbType { CHAR, SHIFT, BACK, MODE, SPACE, OK }

    data class KbKey(val box: Box, val label: String, val type: KbType, val ch: Char = ' ')

    /** One page's keys, and the line above them: its words and message at [titleY], dots at [dotsY]. */
    data class Keyboard(val keys: List<KbKey>, val titleY: Float, val dotsY: Float, val centerX: Float, val left: Float, val right: Float)

    const val KB_LOWER = 0
    const val KB_UPPER = 1
    const val KB_SYMBOLS = 2
    private const val KB_ROW_MAX = 96f
    private const val KB_GAP = 6f

    fun keyboard(lensRight: Float, page: Int): Keyboard {
        val left = lensRight + LENS_GAP
        val right = Panel.WIDTH - KEY_PAD
        val w = right - left
        val top = KEYS_TOP
        val rowH = minOf(KB_ROW_MAX, (Panel.HEIGHT - KEY_PAD - top - 3 * KB_GAP) / 4)
        val unit = (w - 9 * KB_GAP) / 10
        val rowsTop = Panel.HEIGHT - KEY_PAD - 4 * rowH - 3 * KB_GAP
        val keys = mutableListOf<KbKey>()
        /** A row of (label, type, char, width in units), centred. */
        fun row(r: Int, items: List<Triple<String, KbType, Pair<Char, Float>>>) {
            val total = items.sumOf { it.third.second.toDouble() }.toFloat() * unit + (items.size - 1) * KB_GAP
            var x = left + (w - total) / 2
            val t = rowsTop + r * (rowH + KB_GAP)
            for ((label, type, cw) in items) {
                val kw = cw.second * unit
                keys += KbKey(Box(x, t, x + kw, t + rowH), label, type, cw.first)
                x += kw + KB_GAP
            }
        }
        fun chars(s: String) = s.map { Triple(it.toString(), KbType.CHAR, it to 1f) }
        val letters = page != KB_SYMBOLS
        val up = page == KB_UPPER
        if (letters) {
            fun c(s: String) = chars(if (up) s.uppercase() else s)
            row(0, c("qwertyuiop"))
            row(1, c("asdfghjkl"))
            row(2, listOf(Triple("⇧", KbType.SHIFT, ' ' to 1.5f)) + c("zxcvbnm") + Triple("⌫", KbType.BACK, ' ' to 1.5f))
            row(3, listOf(Triple("?123", KbType.MODE, ' ' to 2f), Triple("space", KbType.SPACE, ' ' to 5.6f), Triple("OK", KbType.OK, ' ' to 2f)))
        } else {
            row(0, chars("1234567890"))
            row(1, chars("@#\$_&-+()/"))
            row(2, chars("%*\"':;!?") + Triple("⌫", KbType.BACK, ' ' to 1.5f))
            row(3, listOf(Triple("ABC", KbType.MODE, ' ' to 2f), Triple("space", KbType.SPACE, ' ' to 5.6f), Triple("OK", KbType.OK, ' ' to 2f)))
        }
        return Keyboard(keys, titleY = LINE_Y, dotsY = LINE_Y - 6f, centerX = (left + right) / 2, left = left, right = right)
    }

    /** The key under [x], [y]; -1 for none. */
    fun kbKeyAt(k: Keyboard, x: Float, y: Float): Int = k.keys.indexOfFirst { it.box.contains(x, y) }

    // -- the buttons' marks and names --------------------------------------------------------

    /** A button's glyph is this tall; a guest's own icon (on Resume) this big. */
    const val MARK_H = 24f
    const val APP_MARK = 28f
    /** Between a button's mark and its name, and kept clear inside its edges. */
    const val MARK_GAP = 8f
    const val BUTTON_PAD = 12f

    /** Where a button's mark and name go: [markLeft]/[markTop] the mark's box, [textCenterX] the name's middle. */
    data class Labelled(val markLeft: Float, val markTop: Float, val textCenterX: Float)

    /** The width a name may take beside a mark [markW] wide in [box] (ellipsized to it). */
    fun labelRoom(box: Box, markW: Float): Float =
        (box.width - 2 * BUTTON_PAD - (if (markW > 0f) markW + MARK_GAP else 0f)).coerceAtLeast(0f)

    /**
     * A mark [markW] by [markH] left of a name [textW] wide, the two centred TOGETHER in
     * [box] across and the mark centred down it — so "Panel" with its glyph sits in the
     * middle of its button as the bare word did. No mark ([markW] 0): the name alone, centred.
     */
    fun labelled(box: Box, markW: Float, markH: Float, textW: Float): Labelled {
        if (markW <= 0f) return Labelled(box.centerX, box.centerY, box.centerX)
        val total = markW + MARK_GAP + textW
        val left = box.centerX - total / 2
        return Labelled(left, box.centerY - markH / 2, left + markW + MARK_GAP + textW / 2)
    }

    /** The first button's name, and the other two's. */
    fun buttonNames(guestOnTop: Boolean) = listOf(if (guestOnTop) "Panel" else "Resume", "Front", "Close")

    // -- motion ------------------------------------------------------------------------------
    //
    // The sheet covers the whole rear; its blur and dim come in with [progress]. Its
    // CONTENTS arrive as the control centre's do (Arrival, on [progress]): fading in as one
    // layer, sliding up into place by [arrivalShift], each piece growing about its own
    // middle — the buttons and the grid on the one curve. Scrolled, they go up by [scroll]
    // and fade into the top edge (EdgeFade); a page sliding sideways fades into the sides.

    /** How far below their place the contents stand at [progress]: the control centre's slide, upward. */
    fun arrivalShift(progress: Float): Float = Arrival.offset(progress, FULL)

    /**
     * Where pages fade out at the right: [EdgeFade.BAND] past the contents' end, at the panel's
     * edge. At the left, the layout's own ([Layout.pagesLeft]).
     */
    const val PAGES_RIGHT = RIGHT + EdgeFade.BAND

    /** How strongly the top edge fades the scrolled contents: none at rest, all of it at the slider. */
    fun topFade(scroll: Float): Float = (scroll / STRIP).coerceIn(0f, 1f)
}
