package com.newrearui.launcher.rear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.Log
import android.view.Surface
import android.view.SurfaceControl
import com.newrearui.launcher.Panel
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * What a right-edge Back shows over a guest on a private display (PrivateDisplay). Xiaomi draws its
 * own as a finger comes in from the right edge (SubScreenGestureBack), but that window is on display 1,
 * under the app's picture, and the picture being untrusted, it gets none of the touches
 * ("Dropping untrusted touch event due to /2000"): Back still works (EdgeGestures, a key on the
 * app's display), with nothing to show it coming.
 *
 * Two pieces, modelled on HyperOS's own edge gestures:
 *  - the go-back bump: a tall black crescent out of the right edge at the finger's height, pointed at
 *    both ends and widest in the middle, with a white chevron opening as the swipe goes (its full
 *    brightness once the lift would be Back, [progress] by EdgeGestures' own rule), fading at the lift;
 *  - the quick-app sidebar: drag further in from the edge and hold, and a frosted grey capsule slides
 *    in from the right with one column of large real installed app icons — pinned ones first, marked
 *    with a star. Tap an app to open it on the rear ([onLaunch]); hold an app to pin or unpin it
 *    ([onPin]); drag anywhere on the capsule to scroll, even straight from the opening finger; the
 *    Send to front button at the bottom moves the current rear app to the front display ([onFront]).
 *    It stays open until an app is chosen, Send to front is tapped, or an outside tap closes it;
 *    closing springs smoothly back into the edge bump.
 *
 * Fed by the touch reader ([touch], [touchPill]), which never waits: it only writes volatiles and
 * wakes this one's thread, which draws. Its layer (trusted, so touch-transparent) is made at the
 * first gesture and kept, hidden, for the next; [close] lets it go.
 */
class BackChevron(
    private val layerStack: Int,
    private val rear: RearGeometry,
    /** The apps (and icons) the sidebar shows; read on the drawing thread. */
    private val apps: () -> PortalAppsSnapshot = { PortalAppsSnapshot.EMPTY },
    /** Opens [pkg] on the rear: the service's guest launch. Called off the drawing thread. */
    private val onLaunch: (String) -> Unit = {},
    /** Pins or unpins [pkg] in the quick-app sidebar. Called off the drawing thread. */
    private val onPin: (String, Boolean) -> Unit = { _, _ -> },
    /** Sends the guest on top to the front (the sidebar's bottom Send to front button). Called off the drawing thread. */
    private val onFront: () -> Unit = {},
    /** Plays a tactile cue for sidebar and back-edge interactions. Called off hot render paths. */
    private val onHaptic: (HapticCue) -> Unit = {},
) {

    private val lock = Object()
    /** The gesture's landing, in panel units; NaN with none going. */
    @Volatile private var fromX = Float.NaN
    @Volatile private var fromY = 0f
    @Volatile private var atX = 0f
    @Volatile private var atY = 0f
    /** When the finger lifted (uptime ms); 0 while it is down. */
    @Volatile private var liftedAt = 0L
    /** When the finger first went far enough in to start the hold; 0 while not in the hold zone. */
    @Volatile private var holdStartedAt = 0L
    /** When the sidebar came out; 0 while it has not. */
    @Volatile private var pillShownAt = 0L
    /** The opening finger's height, in panel units: where the back bump sits when it morphs into the sidebar. */
    @Volatile private var morphY = Panel.HEIGHT * 0.5f
    /** How grown and how armed the back bump was at the moment the sidebar opened, so the morph starts exactly from it. */
    @Volatile private var morphGrow = 1f
    @Volatile private var morphArmed = true
    /** When the sidebar began closing; 0 while it is open or opening. */
    @Volatile private var pillClosingAt = 0L
    /** Whether the pill spring is currently driving toward open (true) or closed (false). Guarded by [lock]. */
    @Volatile private var pillTargetOpen = false
    /** Persistent 2nd-order spring for gentle, continuous open/close motion with mid-flight reversal. Guarded by [lock]. */
    private val pillSpring = PhysicsSpring(
        stiffness = PILL_OPEN_STIFFNESS,
        dampingRatio = PILL_OPEN_DAMPING,
        restEpsilon = PILL_SPRING_EPS,
    )
    /** An outside tap that closed the sidebar: its moves and lift are swallowed too. */
    @Volatile private var pillDismissing = false
    @Volatile private var pendingLaunch: String? = null
    @Volatile private var pendingPin: Pair<String, Boolean>? = null
    @Volatile private var pendingFront = false
    private val backArmedLatch = RearHaptics.ThresholdLatch(1f, 0.78f)
    private var pinThresholdHapticFired = false
    /** A finger on the sidebar is its own (kept out of the guest, [touchPill]). */
    @Volatile var ownsPill = false
        private set
    @Volatile private var pillDownAt = 0L
    private var pillDownX = 0f
    private var pillDownY = 0f
    @Volatile private var pillDownCell = -1
    @Volatile private var pillDragging = false
    private var pillScrollStart = 0f
    private var pillLastMoveAt = 0L
    private var pillLastMoveY = 0f
    private var pillScrollVel = 0f
    private var flingActive = false
    private var flingVel = 0f
    private var flingAt = 0L
    /** When the list last scrolled: the scroll indicator fades from here. Guarded by [lock]. */
    @Volatile private var lastScrollAt = 0L
    /** Pin/unpin confirmation toast. Guarded by [lock]. */
    @Volatile private var toastText = ""
    @Volatile private var toastAt = 0L
    /** How far the app list is scrolled, in panel units. Guarded by [lock]. */
    @Volatile private var scrollY = 0f
    /** Optimistic pin changes made on this sidebar until the app's new snapshot agrees. Guarded by [lock]. */
    private val pinOverrides = LinkedHashMap<String, Boolean>()
    /** Bumped on every state change, so a draw cannot miss a touch that lands while it is drawing. Guarded by [lock]. */
    private var changeSeq = 0L
    @Volatile private var thread: Thread? = null
    @Volatile private var failedAt = 0L
    private val cellHit = RectF()
    private val iconFit = RectF()
    /** Live blur region under the capsule, written by [drawPill] and applied by [applyBlur]. */
    private val blurBox = RectF()
    private val blurRadii = FloatArray(4)
    private var blurRadius = 0
    private val blurAppliedBox = RectF()
    private val blurAppliedRadii = FloatArray(4)
    private var blurAppliedRadius = -1
    private var blurAppliedAlpha = 1f
    private var pillLayerAlpha = 1f
    private var blurApplied = false
    private var blurUnsupported = false

    /**
     * One of the reader's events. [open]: asked at a landing only, whether a private guest has the
     * back (the caller's forwardOpen); a gesture that did not start there is not followed.
     */
    fun touch(e: RearTouches.Event, open: () -> Boolean) {
        if (ownsPill) return
        when (e) {
            is RearTouches.Down -> {
                val started = synchronized(lock) {
                    changeSeq++
                    if (e.x < EdgeGestures.BACK_LEFT || !open()) {
                        fromX = Float.NaN; holdStartedAt = 0L
                        false
                    } else {
                        fromX = e.x; fromY = e.y; atX = e.x; atY = e.y; liftedAt = 0L
                        pillShownAt = 0L; pillClosingAt = 0L; pillTargetOpen = false; pillSpring.snap(0f, now()); pillDismissing = false; holdStartedAt = 0L
                        backArmedLatch.reset()
                        pinThresholdHapticFired = false
                        scrollY = 0f
                        pinOverrides.clear()
                        lock.notifyAll()
                        true
                    }
                }
                if (started) wake()
            }
            is RearTouches.Move -> {
                var backTick = false
                synchronized(lock) {
                    if (!fromX.isNaN() && liftedAt == 0L) {
                        atX = e.x; atY = e.y
                        if (pillShownAt == 0L) {
                            backTick = backArmedLatch.update(progress(fromX, fromY, atX, atY))
                            if (reachLocked() >= OPEN_TRAVEL) {
                                if (holdStartedAt == 0L) holdStartedAt = now()
                            } else {
                                holdStartedAt = 0L
                            }
                        }
                        changeSeq++
                        lock.notifyAll()
                    }
                }
                if (backTick) onHaptic(HapticCue.TICK)
                wake()
            }
            is RearTouches.Up -> {
                synchronized(lock) {
                    if (!fromX.isNaN() && liftedAt == 0L) {
                        atX = e.x; atY = e.y; liftedAt = now()
                        holdStartedAt = 0L
                        changeSeq++
                        lock.notifyAll()
                    }
                }
                wake()
            }
        }
    }

    /**
     * A finger on the sidebar, before anything else reads it. True when it is the sidebar's: a
     * tap on an app opens it on the rear, a hold toggles its pin, a drag scrolls the app list, and
     * the floating grid button opens the full app grid. The finger that opened the sidebar keeps
     * it from the moment it comes out, so it can scroll straight away without lifting.
     */
    fun touchPill(e: RearTouches.Event): Boolean {
        if (pillDismissing) {
            if (e is RearTouches.Up) {
                synchronized(lock) {
                    pillDismissing = false
                    changeSeq++
                    lock.notifyAll()
                }
            }
            return true
        }
        if (e is RearTouches.Down) {
            if (ownsPill) return true
            if (pillShownAt == 0L) return false
            if (pillClosingAt != 0L) {
                synchronized(lock) {
                    pillDismissing = true
                    changeSeq++
                    lock.notifyAll()
                }
                return true
            }
            val rect = cellHit
            pillRectOpen(rect)
            if (e.x < rect.left || e.x > rect.right || e.y < rect.top || e.y > rect.bottom) {
                var dismissed = false
                synchronized(lock) {
                    if (pillShownAt != 0L && pillClosingAt == 0L) {
                        startPillCloseLocked(now())
                        pillDismissing = true
                        changeSeq++
                        lock.notifyAll()
                        dismissed = true
                    }
                }
                if (dismissed) onHaptic(HapticCue.TICK)
                wake()
                return true
            }
            val cell = cellAt(e.x, e.y)
            synchronized(lock) {
                ownsPill = true
                pillDownAt = e.atMs
                pillDownX = e.x; pillDownY = e.y
                pillDownCell = cell
                pinThresholdHapticFired = false
                flingActive = false
                flingVel = 0f
                scrollY = scrollY.coerceIn(0f, maxScrollFor(apps().size))
                pillScrollStart = scrollY
                pillLastMoveAt = e.atMs
                pillLastMoveY = e.y
                pillScrollVel = 0f
                pillDragging = false
                pillClosingAt = 0L
                changeSeq++
                lock.notifyAll()
            }
            wake()
            return true
        }
        if (!ownsPill) return false
        when (e) {
            is RearTouches.Move -> {
                synchronized(lock) {
                    val dx = e.x - pillDownX
                    val dy = e.y - pillDownY
                    if (!pillDragging && hypot(dx, dy) > PILL_SCROLL_SLOP) {
                        pillDragging = true
                        pillLastMoveAt = e.atMs
                        pillLastMoveY = e.y
                        pillScrollVel = 0f
                    }
                    if (pillDragging) {
                        val dt = e.atMs - pillLastMoveAt
                        if (dt in 1L..70L) {
                            val inst = -(e.y - pillLastMoveY) / dt
                            pillScrollVel = pillScrollVel * 0.6f + inst * 0.4f
                        } else if (dt > 70L) {
                            pillScrollVel = 0f
                        }
                        pillLastMoveAt = e.atMs
                        pillLastMoveY = e.y
                        val maxScroll = maxScrollFor(apps().size)
                        scrollY = rubberBand(pillScrollStart - dy, maxScroll)
                        lastScrollAt = now()
                    }
                    changeSeq++
                    lock.notifyAll()
                }
                wake()
            }
            is RearTouches.Up -> {
                synchronized(lock) {
                    ownsPill = false
                    val moved = hypot(e.x - pillDownX, e.y - pillDownY)
                    val cell = pillDownCell
                    val held = e.atMs - pillDownAt
                    var launch: String? = null
                    var pinChange: Pair<String, Boolean>? = null
                    var front = false
                    if (!pillDragging && moved <= PILL_SCROLL_SLOP &&
                        (cell == FRONT_CELL || cell >= 0)) {
                        when {
                            cell == FRONT_CELL -> front = true
                            else -> {
                                val snapshot = apps()
                                val pkg = orderedPackages(snapshot, pinOverrides).getOrNull(cell)
                                if (pkg != null) {
                                    if (held >= PILL_LONG_PRESS_MS) {
                                        val next = pkg !in pinnedSet(snapshot, pinOverrides)
                                        pinOverrides[pkg] = next
                                        pinChange = pkg to next
                                    } else {
                                        launch = pkg
                                    }
                                }
                            }
                        }
                    }
                    if (pillDragging) {
                        val maxScroll = maxScrollFor(apps().size)
                        val out = scrollY < 0f || scrollY > maxScroll
                        val v = pillScrollVel.coerceIn(-FLING_MAX, FLING_MAX)
                        if (out || abs(v) >= FLING_MIN) {
                            flingActive = true
                            flingVel = if (out) 0f else v
                            flingAt = now()
                            lastScrollAt = now()
                        }
                    }
                    if (launch != null) pendingLaunch = launch
                    if (pinChange != null) {
                        val (pkg, on) = pinChange
                        pendingPin = pkg to on
                        toastText = if (on) "Pinned" else "Unpinned"
                        toastAt = now()
                    }
                    if (front) pendingFront = true
                    if (launch != null || front) startPillCloseLocked(now())
                    pillDownCell = -1
                    pillDragging = false
                    pillLastMoveAt = 0L
                    pillScrollVel = 0f
                    fromX = Float.NaN
                    liftedAt = 0L
                    holdStartedAt = 0L
                    changeSeq++
                    lock.notifyAll()
                }
                wake()
                return true
            }
            is RearTouches.Down -> return true
        }
        return true
    }

    /** The gesture dropped where it is (the sheet or the control centre took the finger): faded out. */
    fun cancel() {
        val changed = synchronized(lock) {
            var any = false
            if (!fromX.isNaN() && liftedAt == 0L) { liftedAt = now(); holdStartedAt = 0L; any = true }
            if (pillShownAt != 0L && pillClosingAt == 0L) { startPillCloseLocked(now()); any = true }
            if (pillDismissing) { pillDismissing = false; any = true }
            if (ownsPill) {
                ownsPill = false; pillDownCell = -1; pillDragging = false; flingActive = false; flingVel = 0f; any = true
            }
            if (any) { changeSeq++; lock.notifyAll() }
            any
        }
        if (changed) wake()
    }

    /** Whether the quick-app sidebar is up or opening: a right-edge lift now is not a Back. */
    fun blocksBack(): Boolean = (pillShownAt != 0L && pillClosingAt == 0L) || ownsPill

    /** Whether the sidebar is up, opening or closing: the guest under it must get none of those touches. */
    fun blocksForward(): Boolean = pillShownAt != 0L || ownsPill || pillDismissing

    fun close() {
        thread?.interrupt()
    }

    private fun wake() {
        synchronized(lock) {
            if (thread?.isAlive != true) {
                if (failedAt != 0L && now() - failedAt < RETRY_MS) return
                thread = Thread(::run, "portal-back-chevron").apply { isDaemon = true; start() }
            }
            lock.notifyAll()
        }
    }

    private fun reachLocked(): Float = (fromX - atX) - abs(atY - fromY)

    private fun maybeOpenOnHoldLocked(now: Long): Boolean {
        if (fromX.isNaN() || liftedAt != 0L || pillShownAt != 0L || holdStartedAt == 0L) return false
        if (now - holdStartedAt < OPEN_HOLD_MS || reachLocked() < OPEN_TRAVEL) return false
        return openPillFromHoldLocked(now)
    }

    private fun openPillFromHoldLocked(now: Long): Boolean {
        pillShownAt = now
        morphY = atY
        val p = progress(fromX, fromY, atX, atY)
        morphGrow = easeOut(p.coerceIn(0f, 1f))
        morphArmed = p >= 1f
        pillClosingAt = 0L
        pillTargetOpen = true
        pillSpring.stiffness = PILL_OPEN_STIFFNESS
        pillSpring.dampingRatio = PILL_OPEN_DAMPING
        pillSpring.snap(0f, now)
        pillSpring.retarget(1f, now, addVelocity = PILL_OPEN_INIT_VEL)
        pillDismissing = false
        holdStartedAt = 0L
        scrollY = 0f
        flingActive = false
        flingVel = 0f
        pillScrollVel = 0f
        pillLastMoveAt = now
        pillLastMoveY = atY
        lastScrollAt = 0L
        toastAt = 0L
        // Hand the opening finger to the sidebar itself: it can scroll without lifting first.
        ownsPill = true
        pillDownAt = now
        pillDownX = atX
        pillDownY = atY
        pillDownCell = -1
        pillScrollStart = 0f
        pillDragging = false
        fromX = Float.NaN
        liftedAt = 0L
        changeSeq++
        return true
    }

    private fun startPillCloseLocked(now: Long) {
        if (pillShownAt == 0L) return
        if (pillClosingAt == 0L) pillClosingAt = now
        pillTargetOpen = false
        pillSpring.step(now)
        pillSpring.stiffness = PILL_CLOSE_STIFFNESS
        pillSpring.dampingRatio = PILL_CLOSE_DAMPING
        val cur = pillSpring.value.coerceIn(0.01f, 1f)
        pillSpring.retarget(0f, now, addVelocity = -PILL_CLOSE_INIT_VEL * cur)
        changeSeq++
    }

    private fun pillOpenEnough(): Boolean = pillShownAt != 0L && pillClosingAt == 0L

    /** The sidebar's open rectangle, in panel units. */
    private fun pillRectOpen(out: RectF) {
        val left = Panel.WIDTH - PILL_RIGHT - PILL_W
        out.set(left, PILL_TOP, left + PILL_W, PILL_TOP + PILL_H)
    }

    /** The bottom Send to front button's rectangle, in panel units. */
    private fun frontButtonRect(pill: RectF, out: RectF) {
        val cx = pill.centerX()
        val bottom = pill.bottom - PILL_BOTTOM_PAD
        val top = bottom - PILL_FRONT_BTN
        val half = PILL_FRONT_BTN * 0.5f
        out.set(cx - half, top, cx + half, bottom)
    }

    /** Which app cell of the open sidebar is at ([x], [y]) in panel units, -1 for none, [FRONT_CELL] for Send to front. */
    private fun cellAt(x: Float, y: Float): Int {
        if (!pillOpenEnough()) return -1
        val rect = cellHit
        pillRectOpen(rect)
        if (x < rect.left || x > rect.right || y < rect.top || y > rect.bottom) return -1
        val btnCx = rect.centerX()
        val frontBottom = rect.bottom - PILL_BOTTOM_PAD
        val frontTop = frontBottom - PILL_FRONT_BTN
        if (abs(x - btnCx) <= PILL_FRONT_BTN * 0.5f + 6f && y >= frontTop - 6f && y <= frontBottom + 6f) return FRONT_CELL
        if (y >= frontTop - 6f) return -1
        if (abs(x - rect.centerX()) > PILL_ICON * 0.5f + 12f) return -1
        val viewY = y - (rect.top + PILL_TOP_PAD)
        if (viewY < 0f || viewY >= PILL_VIEW_H) return -1
        val localY = viewY + scrollY
        if (localY < 0f) return -1
        val stepY = PILL_CELL_H + PILL_ROW_GAP
        val row = (localY / stepY).toInt()
        if (localY - row * stepY > PILL_CELL_H) return -1
        return if (row in 0 until apps().size) row else -1
    }

    private fun maxScrollFor(count: Int): Float {
        if (count <= 0) return 0f
        val content = count * PILL_CELL_H + (count - 1) * PILL_ROW_GAP
        return (content + PILL_CLUSTER_H + 16f - PILL_VIEW_H).coerceAtLeast(0f)
    }

    /** Drag resistance past the top or bottom: it gives a little, then springs back on release. */
    private fun rubberBand(raw: Float, maxScroll: Float): Float = when {
        raw < 0f -> raw * OVERSCROLL
        raw > maxScroll -> maxScroll + (raw - maxScroll) * OVERSCROLL
        else -> raw
    }

    /** One frame of fling or spring-back. Called under [lock] on the drawing thread. */
    private fun stepScrollLocked(nowMs: Long) {
        if (!flingActive) return
        val dt = (nowMs - flingAt).coerceIn(1L, 32L)
        flingAt = nowMs
        val maxScroll = maxScrollFor(apps().size)
        if (scrollY < 0f || scrollY > maxScroll) {
            val target = if (scrollY < 0f) 0f else maxScroll
            scrollY += (target - scrollY) * (1f - exp(-dt.toFloat() / SPRING_MS))
            flingVel = 0f
            if (abs(target - scrollY) < 0.35f) {
                scrollY = target
                flingActive = false
            }
        } else {
            scrollY += flingVel * dt
            flingVel *= exp(-dt.toFloat() / FLING_TAU_MS)
            if (scrollY <= 0f && flingVel < 0f) {
                scrollY = 0f; flingActive = false; flingVel = 0f
            } else if (scrollY >= maxScroll && flingVel > 0f) {
                scrollY = maxScroll; flingActive = false; flingVel = 0f
            } else if (abs(flingVel) < FLING_STOP) {
                flingActive = false; flingVel = 0f
                scrollY = scrollY.coerceIn(0f, maxScroll)
            }
        }
        lastScrollAt = nowMs
        changeSeq++
    }

    private fun pinnedSet(snapshot: PortalAppsSnapshot, overrides: Map<String, Boolean>): Set<String> {
        val set = HashSet<String>(snapshot.pinnedCount + overrides.size)
        for (i in 0 until min(snapshot.pinnedCount, snapshot.size)) set += snapshot.packages[i]
        if (overrides.isNotEmpty()) {
            for ((pkg, on) in overrides) {
                if (pkg !in snapshot.packages) continue
                if (on) set += pkg else set -= pkg
            }
        }
        return set
    }

    private fun orderedPackages(snapshot: PortalAppsSnapshot, overrides: Map<String, Boolean>): List<String> {
        val pinned = pinnedSet(snapshot, overrides)
        val out = ArrayList<String>(snapshot.size)
        for (pkg in snapshot.packages) if (pkg in pinned) out += pkg
        for (pkg in snapshot.packages) if (pkg !in pinned) out += pkg
        return out
    }

    private fun run() {
        var clipParent: SurfaceControl? = null
        var sc: SurfaceControl? = null
        var surface: Surface? = null
        try {
            val w = (LAYER_W * rear.fitX).toInt()
            val offsetX = rear.widthPx - w
            clipParent = ShellLayer.createContainer("portal-back-chevron-clip", layerStack, ShellLayer.Z_CHEVRON, trusted = true, visible = true)
            sc = ShellLayer.create("portal-back-chevron", layerStack, 0, w, rear.heightPx, trusted = true, visible = false, parent = clipParent)
            SurfaceControl.Transaction().use { it.setPosition(sc, offsetX.toFloat(), 0f).apply() }
            val s = Surface(sc)
            surface = s
            runCatching {
                s.setFrameRate(120f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT, Surface.CHANGE_FRAME_RATE_ALWAYS)
            }.onFailure { Log.w(TAG, "sidebar: refresh-rate request unavailable: ${it.message}") }
            val fill = Paint(Paint.ANTI_ALIAS_FLAG)
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
            val fadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
            val arrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
                strokeWidth = STROKE * rear.fitY
            }
            val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.DEFAULT
                textAlign = Paint.Align.LEFT
            }
            val pillPath = Path()
            val cellPath = Path()
            val rect = RectF()
            val cellRect = RectF()
            val iconRect = RectF()
            val path = Path()
            val chev = Path()
            var shown = false
            var hardware = true
            var lastDrawnSeq = -1L
            while (!Thread.currentThread().isInterrupted) {
                var x0 = Float.NaN
                var lifted = 0L
                var pillAt = 0L
                var pillTarget = false
                var springT = 0f
                var springMoving = false
                var launch: String? = null
                var pin: Pair<String, Boolean>? = null
                var front = false
                var openHaptic = false
                var pinHaptic = false
                var frameAnim = false
                synchronized(lock) {
                    while (!Thread.currentThread().isInterrupted) {
                        val now = now()
                        if (maybeOpenOnHoldLocked(now)) openHaptic = true
                        stepScrollLocked(now)
                        if (ownsPill && !pillDragging && pillDownCell >= 0 &&
                            !pinThresholdHapticFired && now - pillDownAt >= PILL_LONG_PRESS_MS
                        ) {
                            pinThresholdHapticFired = true
                            pinHaptic = true
                        }
                        x0 = fromX
                        lifted = liftedAt
                        pillAt = pillShownAt
                        pillTarget = pillTargetOpen
                        springT = if (pillAt != 0L) pillSpring.step(now) else 0f
                        springMoving = pillAt != 0L && !pillSpring.settled
                        launch = pendingLaunch
                        pendingLaunch = null
                        pin = pendingPin
                        pendingPin = null
                        front = pendingFront
                        pendingFront = false
                        val bumpFade = if (x0.isNaN()) 0f else if (lifted == 0L) 1f else 1f - (now - lifted) / FADE_MS.toFloat()
                        val pillOn = pillAt != 0L && (pillTarget || springMoving || springT > 0.002f)
                        val fling = flingActive
                        val toastAnim = toastAt != 0L && now < toastAt + TOAST_MS
                        val pressAnim = ownsPill && !pillDragging && pillDownCell != -1 && now < pillDownAt + PILL_LONG_PRESS_MS + 40L
                        val scrollAnim = lastScrollAt != 0L && now < lastScrollAt + SCROLL_INDICATOR_MS
                        frameAnim = fling || toastAnim || pressAnim || scrollAnim || (pillOn && springMoving)
                        val needDraw = (!x0.isNaN() && bumpFade > 0f) ||
                            (pillOn && (frameAnim || !shown || lastDrawnSeq != changeSeq)) ||
                            launch != null || pin != null || front
                        if (needDraw) break
                        if (!pillOn && shown) {
                            SurfaceControl.Transaction().use { it.setVisibility(sc, false).apply() }
                            clearBlur(sc, clipParent, offsetX, w)
                            shown = false
                            lastDrawnSeq = -1L
                        }
                        if (!x0.isNaN() && bumpFade <= 0f) { fromX = Float.NaN; holdStartedAt = 0L }
                        if (pillAt != 0L && !pillOn) {
                            pillShownAt = 0L; pillClosingAt = 0L; pillTargetOpen = false; pillSpring.snap(0f, now)
                            pillDownCell = -1; scrollY = 0f; flingActive = false; flingVel = 0f; toastAt = 0L; lastScrollAt = 0L
                        }
                        lock.wait(IDLE_MS)
                    }
                }
                if (openHaptic) onHaptic(HapticCue.CONFIRM)
                if (pinHaptic) onHaptic(HapticCue.CONFIRM)
                if (launch != null) {
                    val pkg = launch
                    Thread({ runCatching { onLaunch(pkg) } }, "opener-launch").apply { isDaemon = true; start() }
                }
                if (pin != null) {
                    val (pkg, on) = pin
                    Thread({ runCatching { onPin(pkg, on) } }, "opener-pin").apply { isDaemon = true; start() }
                }
                if (front) {
                    onHaptic(HapticCue.THUD)
                    Thread({ runCatching { onFront() } }, "opener-front").apply { isDaemon = true; start() }
                }
                val seenSeq = synchronized(lock) { changeSeq }
                val frameBegan = now()
                val now = frameBegan
                val bumpFade = if (x0.isNaN()) 0f else if (lifted == 0L) 1f else 1f - (now - lifted) / FADE_MS.toFloat()
                var drewPill = false
                val c = if (hardware) {
                    try {
                        s.lockHardwareCanvas()
                    } catch (_: Throwable) {
                        hardware = false
                        s.lockCanvas(null)
                    }
                } else {
                    s.lockCanvas(null)
                }
                try {
                    c.drawColor(0, PorterDuff.Mode.CLEAR)
                    if (pillAt != 0L) {
                        val closing = !pillTarget
                        val tVisual = springT.coerceIn(0f, 1f)
                        pillLayerAlpha = if (closing) smoothstep(0f, 0.24f, tVisual) else 1f
                        if (!(closing && pillLayerAlpha <= 0.002f && !springMoving)) {
                            drawPill(c, w, now, springT, closing, pillPath, cellPath, rect, cellRect, iconRect, fill, stroke, fadePaint, arrow, iconPaint, glyphPaint, textPaint)
                            drewPill = true
                        }
                    }
                    if (pillAt == 0L && !x0.isNaN() && bumpFade > 0f) {
                        val p = progress(x0, fromY, atX, atY)
                        val armed = p >= 1f
                        val grow = easeOut(p.coerceIn(0f, 1f))
                        val reach = (MIN_REACH + (MAX_REACH - MIN_REACH) * grow) * rear.fitX
                        val half = HALF_H * rear.fitY * (0.72f + 0.28f * grow)
                        val cy = (atY * rear.fitY).coerceIn(half + 4f, rear.heightPx - half - 4f)
                        val right = w.toFloat()
                        path.reset()
                        path.moveTo(right, cy - half)
                        path.cubicTo(right - reach * 1.33f, cy - half * 0.46f, right - reach * 1.33f, cy + half * 0.46f, right, cy + half)
                        path.close()
                        fill.style = Paint.Style.FILL
                        fill.color = argb((if (armed) 0.90f else 0.68f) * bumpFade, 6, 7, 10)
                        c.drawPath(path, fill)
                        val arm = ARM * rear.fitY * (0.62f + 0.38f * grow)
                        val tipX = right - reach * 0.68f
                        val backX = tipX + arm * 0.66f
                        chev.reset()
                        chev.moveTo(backX, cy - arm); chev.lineTo(tipX, cy); chev.lineTo(backX, cy + arm)
                        arrow.color = argb((if (armed) 1f else 0.55f + 0.35f * grow) * bumpFade, 255, 255, 255)
                        if (reach > (MIN_REACH + 3f) * rear.fitX) c.drawPath(chev, arrow)
                    }
                } finally {
                    s.unlockCanvasAndPost(c)
                }
                lastDrawnSeq = seenSeq
                if (drewPill) applyBlur(sc, clipParent, offsetX, w) else if (blurApplied) clearBlur(sc, clipParent, offsetX, w)
                if (!shown) { SurfaceControl.Transaction().use { it.setVisibility(sc, true).apply() }; shown = true }
                val waitMs = nextWaitMs(pillAt, x0, frameAnim)
                val spent = now() - frameBegan
                val paced = if (waitMs <= FRAME_MS) (waitMs - spent).coerceAtLeast(1L) else waitMs
                synchronized(lock) {
                    if (changeSeq == seenSeq) lock.wait(paced)
                }
            }
        } catch (_: InterruptedException) {
        } catch (e: ShellLayer.Untrusted) {
            failedAt = now()
            Log.w(TAG, "back chevron: not shown, no trusted overlay: ${e.message}")
        } catch (e: Throwable) {
            failedAt = now()
            Log.w(TAG, "back chevron stopped: ${e.message}")
        } finally {
            runCatching { surface?.release() }
            ShellLayer.remove(sc)
            ShellLayer.remove(clipParent)
            synchronized(lock) { if (thread === Thread.currentThread()) thread = null }
        }
    }

    private fun nextWaitMs(pillAt: Long, x0: Float, frameAnim: Boolean): Long {
        if (frameAnim) return FRAME_MS
        if (pillAt != 0L) return IDLE_MS
        if (!x0.isNaN()) return FRAME_MS
        return FRAME_MS
    }

    /** Applies the capsule's live blur region (with asymmetric left/right corner clipping) when shape or radius moves. */
    private fun applyBlur(sc: SurfaceControl, clipParent: SurfaceControl, offsetX: Int, layerW: Int) {
        val same = blurApplied && blurRadius == blurAppliedRadius && pillLayerAlpha == blurAppliedAlpha &&
            blurBox.left == blurAppliedBox.left && blurBox.top == blurAppliedBox.top &&
            blurBox.right == blurAppliedBox.right && blurBox.bottom == blurAppliedBox.bottom &&
            blurRadii[0] == blurAppliedRadii[0] && blurRadii[1] == blurAppliedRadii[1] &&
            blurRadii[2] == blurAppliedRadii[2] && blurRadii[3] == blurAppliedRadii[3]
        if (same) return
        val ok = runCatching {
            SurfaceControl.Transaction().use { t ->
                t.setAlpha(sc, pillLayerAlpha)
                val region = ShellOverlay.blurRegionCorners(
                    t, sc, blurBox.left, blurBox.top, blurBox.right, blurBox.bottom, blurRadius,
                    blurRadii[0], blurRadii[1], blurRadii[2], blurRadii[3],
                )
                if (!region) {
                    // Firmware without setBlurRegions: intersect parent (right radius) and child (left radius)
                    // so blur matches asymmetric corners without any mid-capsule seam or corner overhang.
                    val rLeft = blurRadii[0]
                    val rRight = blurRadii[1]
                    val cLeft = floor(blurBox.left.toDouble()).toInt().coerceAtLeast(0)
                    val cTop = floor(blurBox.top.toDouble()).toInt().coerceAtLeast(0)
                    val cRight = ceil(blurBox.right.toDouble()).toInt().coerceIn(cLeft + 1, layerW)
                    val cBottom = ceil(blurBox.bottom.toDouble()).toInt().coerceIn(cTop + 1, rear.heightPx)
                    val pad = ceil(max(rLeft, rRight).toDouble() + 16.0).toInt()
                    t.setCrop(
                        clipParent,
                        Rect((offsetX + cLeft - pad).coerceAtLeast(0), cTop, offsetX + cRight, cBottom),
                    )
                    ShellOverlay.roundCorners(t, clipParent, rRight)
                    t.setCrop(sc, Rect(cLeft, cTop, cRight + pad, cBottom))
                    ShellOverlay.roundCorners(t, sc, rLeft)
                    if (!blurUnsupported && (blurRadius > 0 || blurAppliedRadius > 0)) {
                        val blurred = ShellOverlay.blurUnder(t, sc, blurRadius)
                        if (!blurred && blurRadius > 0) {
                            blurUnsupported = true
                            Log.w(TAG, "sidebar: no background blur on this firmware; using the frosted tint alone")
                        }
                    }
                }
                t.apply()
            }
        }.isSuccess
        if (ok) {
            blurApplied = true
            blurAppliedRadius = blurRadius
            blurAppliedAlpha = pillLayerAlpha
            blurAppliedBox.set(blurBox)
            System.arraycopy(blurRadii, 0, blurAppliedRadii, 0, 4)
        }
    }

    /** Restores the shared layer and parent clip to uncropped, opaque, unblurred state for normal back swipes. */
    private fun clearBlur(sc: SurfaceControl, clipParent: SurfaceControl, offsetX: Int, layerW: Int) {
        if (!blurApplied) return
        val ok = runCatching {
            SurfaceControl.Transaction().use { t ->
                t.setAlpha(sc, 1f)
                val region = ShellOverlay.blurRegionCorners(t, sc, 0f, 0f, 0f, 0f, 0, 0f, 0f, 0f, 0f)
                if (!region) {
                    t.setCrop(clipParent, Rect(0, 0, rear.widthPx, rear.heightPx))
                    ShellOverlay.roundCorners(t, clipParent, 0f)
                    t.setCrop(sc, Rect(0, 0, layerW, rear.heightPx))
                    ShellOverlay.roundCorners(t, sc, 0f)
                    if (!blurUnsupported && blurAppliedRadius > 0) {
                        ShellOverlay.blurUnder(t, sc, 0)
                    }
                }
                t.apply()
            }
        }.isSuccess
        if (ok) {
            blurApplied = false
            blurAppliedRadius = -1
            blurAppliedAlpha = 1f
            blurAppliedBox.setEmpty()
            blurAppliedRadii.fill(0f)
        }
    }

    private fun drawPill(
        c: Canvas,
        layerWidthPx: Int,
        nowMs: Long,
        springT: Float,
        closing: Boolean,
        pillPath: Path,
        cellPath: Path,
        rect: RectF,
        cellRect: RectF,
        iconRect: RectF,
        fill: Paint,
        stroke: Paint,
        fadePaint: Paint,
        arrow: Paint,
        iconPaint: Paint,
        glyphPaint: Paint,
        textPaint: Paint,
    ) {
        val fx = rear.fitX
        val fy = rear.fitY
        val topOpen = PILL_TOP * fy
        val bottomOpen = topOpen + PILL_H * fy
        val rightOpen = layerWidthPx - PILL_RIGHT * fx
        val leftOpen = rightOpen - PILL_W * fx
        val corners = capsuleCorners(rear)

        // PhysicsSpring drives continuous open/close motion with natural launch momentum and gentle
        // deceleration; reversing mid-flight preserves current position and velocity without snapping.
        val tPos = springT.coerceIn(0f, 1.03f)
        val tVisual = springT.coerceIn(0f, 1f)
        val morph = closing || springT < 0.999f
        val halfBump = HALF_H * fy * (0.72f + 0.28f * morphGrow)
        val reachBump = (MIN_REACH + (MAX_REACH - MIN_REACH) * morphGrow) * fx
        val armBump = ARM * fy * (0.62f + 0.38f * morphGrow)
        val bumpFill = if (morphArmed) 0.90f else 0.68f
        val bumpArrow = if (morphArmed) 1f else 0.55f + 0.35f * morphGrow
        val cyBump = (morphY * fy).coerceIn(halfBump + 4f, rear.heightPx - halfBump - 4f)
        val left: Float
        val right: Float
        val top: Float
        val bottom: Float
        val leftCorner: Float
        val rightCorner: Float
        if (morph) {
            val startLeft = layerWidthPx - reachBump
            val startRight = layerWidthPx.toFloat()
            val startTop = cyBump - halfBump
            val startBottom = cyBump + halfBump
            val startR = min((startRight - startLeft) / 2f, (startBottom - startTop) / 2f)
            left = lerp(startLeft, leftOpen, tPos)
            right = lerp(startRight, rightOpen, tPos)
            top = lerp(startTop, topOpen, tPos)
            bottom = lerp(startBottom, bottomOpen, tPos)
            val maxCurR = min((right - left).coerceAtLeast(0f) * 0.5f, (bottom - top).coerceAtLeast(0f) * 0.5f)
            leftCorner = lerp(startR, corners.left, tVisual).coerceIn(0f, maxCurR)
            rightCorner = lerp(startR, corners.right, tVisual).coerceIn(0f, maxCurR)
        } else {
            left = leftOpen
            right = rightOpen
            top = topOpen
            bottom = bottomOpen
            leftCorner = corners.left
            rightCorner = corners.right
        }
        val bgAlpha = smoothstep(0f, 0.22f, tVisual)
        val contentAlpha = if (closing) smoothstep(0.28f, 0.85f, tVisual) else smoothstep(0.14f, 0.62f, tVisual)
        val bumpT = ((0.28f - tVisual) / 0.28f).coerceIn(0f, 1f)
        val bumpFade = if (morph) bumpT * bumpT * (3f - 2f * bumpT) else 0f
        val radii = floatArrayOf(
            leftCorner, leftCorner,
            rightCorner, rightCorner,
            rightCorner, rightCorner,
            leftCorner, leftCorner,
        )
        rect.set(left, top, right, bottom)
        pillPath.reset()
        pillPath.addRoundRect(rect, radii, Path.Direction.CW)
        blurBox.set(
            left.coerceAtLeast(0f), top.coerceAtLeast(0f),
            right.coerceAtMost(layerWidthPx.toFloat()), bottom.coerceAtMost(rear.heightPx.toFloat()),
        )
        val blurMaxR = min((blurBox.right - blurBox.left) / 2f, (blurBox.bottom - blurBox.top) / 2f).coerceAtLeast(0f)
        val blurL = leftCorner.coerceIn(0f, blurMaxR)
        val blurR = rightCorner.coerceIn(0f, blurMaxR)
        blurRadii[0] = blurL
        blurRadii[1] = blurR
        blurRadii[2] = blurR
        blurRadii[3] = blurL
        blurRadius = Math.round(BLUR_PX * smoothstep(0.04f, 0.44f, tVisual))
        fill.style = Paint.Style.FILL
        fill.shader = null
        fill.color = argb(0.44f * bgAlpha, 74, 74, 78)
        c.drawPath(pillPath, fill)
        val borderA = 0.26f * smoothstep(0.04f, 0.40f, tVisual)
        stroke.style = Paint.Style.STROKE
        stroke.strokeCap = Paint.Cap.BUTT
        stroke.color = argb(borderA, 255, 255, 255)
        stroke.strokeWidth = 1.2f * fx
        c.drawPath(pillPath, stroke)
        if (morph && bumpFade > 0f) {
            // Follow the live capsule bounds so the handle silhouette stays inside the
            // shrinking capsule and lands exactly on the bump when the morph reaches zero.
            val bumpRight = right
            val bumpCy = (top + bottom) / 2f
            val bumpHalf = (bottom - top) / 2f
            val bumpReach = right - left
            cellPath.reset()
            cellPath.moveTo(bumpRight, bumpCy - bumpHalf)
            cellPath.cubicTo(bumpRight - bumpReach * 1.33f, bumpCy - bumpHalf * 0.46f, bumpRight - bumpReach * 1.33f, bumpCy + bumpHalf * 0.46f, bumpRight, bumpCy + bumpHalf)
            cellPath.close()
            fill.style = Paint.Style.FILL
            fill.color = argb(bumpFill * bumpFade, 6, 7, 10)
            c.drawPath(cellPath, fill)
            val tipX = bumpRight - bumpReach * 0.68f
            val backX = tipX + armBump * 0.66f
            cellPath.reset()
            cellPath.moveTo(backX, bumpCy - armBump); cellPath.lineTo(tipX, bumpCy); cellPath.lineTo(backX, bumpCy + armBump)
            arrow.color = argb(bumpArrow * bumpFade, 255, 255, 255)
            c.drawPath(cellPath, arrow)
        }
        if (rect.width() <= 4f || rect.height() <= 4f || (closing && contentAlpha <= 0.01f && tVisual <= 0.28f)) {
            return
        }

        val snapshot = apps()
        val overrides: Map<String, Boolean>
        val scroll: Float
        synchronized(lock) {
            val pinnedNow = snapshot.packages.take(snapshot.pinnedCount).toSet()
            val it = pinOverrides.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (entry.key !in snapshot.packages || (entry.key in pinnedNow) == entry.value) it.remove()
            }
            overrides = HashMap(pinOverrides)
            val maxScroll = maxScrollFor(snapshot.size)
            scroll = scrollY.coerceIn(-PILL_ICON, maxScroll + PILL_ICON)
        }
        val items = orderedPackages(snapshot, overrides)
        val pinned = pinnedSet(snapshot, overrides)
        val centerX = (left + right) / 2f
        val cy = (top + bottom) / 2f
        val pressCell = if (ownsPill && !pillDragging) pillDownCell else -1
        val pressElapsed = if (pressCell != -1) (nowMs - pillDownAt).coerceAtLeast(0L) else 0L
        val pressT = if (pressCell != -1) easeOut((pressElapsed / PRESS_MS.toFloat()).coerceIn(0f, 1f)) else 0f
        var pressedLabel: String? = null
        var pressedPinned = false

        c.save()
        c.clipPath(pillPath)
        val contentScale = if (morph) lerp(0.86f, 1f, if (closing) tVisual else easeOut(tVisual)) else 1f
        val layoutTop = cy - PILL_H * fy / 2f
        val layoutBottom = cy + PILL_H * fy / 2f
        val gridTop = layoutTop + PILL_TOP_PAD * fy
        val stepY = (PILL_CELL_H + PILL_ROW_GAP) * fy
        val iconSizeX = PILL_ICON * fx
        val iconSizeY = PILL_ICON * fy
        val badgeScale = min(fx, fy)
        val iconsLayer = c.saveLayer(left, top, right, bottom, null)
        if (contentScale != 1f) c.scale(contentScale, contentScale, centerX, cy)
        if (items.isEmpty()) {
            drawCenteredText(c, "Loading apps…", centerX, cy, 14f * fy, contentAlpha * 0.85f, textPaint)
        } else {
            for (i in items.indices) {
                val itemT = if (morph) {
                    if (closing) contentAlpha else ((tVisual - 0.14f - i * 0.025f) / 0.56f).coerceIn(0f, 1f)
                } else 1f
                if (itemT <= 0f) continue
                val itemEase = if (closing) itemT else easeOut(itemT)
                val itemAlpha = if (morph) itemEase else contentAlpha
                if (itemAlpha <= 0.01f) continue
                val cellTop = gridTop + i * stepY - scroll * fy
                val cellBottom = cellTop + iconSizeY
                if (cellBottom < layoutTop - 8f || cellTop > layoutBottom + 8f) continue
                val pkg = items[i]
                val index = snapshot.packages.indexOf(pkg)
                val label = if (index in snapshot.labels.indices) snapshot.labels[index] else pkg
                val isPinned = pkg in pinned
                val pressed = i == pressCell
                val shift = if (morph && !closing) (1f - itemEase) * 8f * fx else 0f
                val itemScale = (if (morph && !closing) 0.90f + 0.10f * itemEase else 1f) * (if (pressed) 1f - 0.065f * pressT else 1f)
                val iconLeft = centerX - iconSizeX / 2f + shift
                iconRect.set(iconLeft, cellTop, iconLeft + iconSizeX, cellBottom)
                if (pressed) {
                    pressedLabel = label
                    pressedPinned = isPinned
                    fill.style = Paint.Style.FILL
                    fill.color = argb((0.10f + 0.10f * pressT) * contentAlpha, 255, 255, 255)
                    val pad = 8f * fx
                    cellRect.set(iconRect.left - pad, iconRect.top - pad * 0.85f, iconRect.right + pad, iconRect.bottom + pad * 0.85f)
                    c.drawRoundRect(cellRect, iconSizeX * 0.25f + pad, iconSizeX * 0.25f + pad, fill)
                }
                if (itemScale != 1f) {
                    val cxi = iconRect.centerX()
                    val cyi = iconRect.centerY()
                    val hw = iconRect.width() * itemScale / 2f
                    val hh = iconRect.height() * itemScale / 2f
                    iconRect.set(cxi - hw, cyi - hh, cxi + hw, cyi + hh)
                }
                val iconRadius = iconSizeX * 0.25f * itemScale
                val bmp = if (index >= 0) snapshot.icon(index) else null
                cellPath.reset()
                cellPath.addRoundRect(iconRect, iconRadius, iconRadius, Path.Direction.CW)
                c.save()
                c.clipPath(cellPath)
                if (bmp != null && !bmp.isRecycled) {
                    iconPaint.alpha = (255 * itemAlpha).toInt().coerceIn(0, 255)
                    drawIconFit(c, bmp, iconRect, iconPaint)
                } else {
                    fill.style = Paint.Style.FILL
                    fill.color = argb(0.22f * itemAlpha, 255, 255, 255)
                    c.drawRect(iconRect, fill)
                    drawCenteredText(c, label.take(1).uppercase(), iconRect.centerX(), iconRect.centerY(), PILL_ICON * 0.42f * fy, itemAlpha * 0.9f, textPaint)
                }
                c.restore()
                if (isPinned) {
                    val bx = iconRect.right - 13f * fx
                    val by = iconRect.top + 13f * fy
                    val br = PILL_BADGE_R * badgeScale
                    fill.style = Paint.Style.FILL
                    fill.color = argb(0.96f * itemAlpha, 255, 255, 255)
                    c.drawCircle(bx, by, br, fill)
                    drawCenteredText(c, "★", bx, by, 13f * badgeScale, itemAlpha, textPaint, rgb = 0x181A20)
                }
                if (pressed) {
                    val progress = (pressElapsed / PILL_LONG_PRESS_MS.toFloat()).coerceIn(0f, 1f)
                    if (progress > 0.02f) {
                        val ringPad = 7f * fx
                        cellRect.set(iconRect.left - ringPad, iconRect.top - ringPad, iconRect.right + ringPad, iconRect.bottom + ringPad)
                        stroke.style = Paint.Style.STROKE
                        stroke.strokeCap = Paint.Cap.ROUND
                        stroke.strokeWidth = 2.4f * fx
                        stroke.color = argb(0.16f * contentAlpha, 255, 255, 255)
                        c.drawArc(cellRect, -90f, 360f, false, stroke)
                        stroke.color = argb((0.72f + 0.28f * progress) * contentAlpha, 255, 255, 255)
                        c.drawArc(cellRect, -90f, 360f * easeOut(progress), false, stroke)
                        stroke.strokeCap = Paint.Cap.BUTT
                    }
                }
            }
        }
        // Fade only the icons near the bottom, not the frosted background: the capsule stays
        // blurred all the way down while the Send to front button sits cleanly at the bottom.
        val clusterTopY = layoutBottom - (PILL_CLUSTER_H + PILL_BOTTOM_PAD) * fy
        val fadeTop = clusterTopY - 30f * fy
        val fadeEnd = clusterTopY - 2f * fy
        fadePaint.shader = LinearGradient(
            0f, fadeTop, 0f, fadeEnd,
            argb(0f, 0, 0, 0),
            argb(1f, 0, 0, 0),
            Shader.TileMode.CLAMP,
        )
        fadePaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
        val fadeHalfW = PILL_W * fx / 2f
        val fadeBottom = cy + (bottom - cy) / contentScale.coerceAtLeast(0.01f)
        c.drawRect(centerX - fadeHalfW, fadeTop, centerX + fadeHalfW, fadeBottom, fadePaint)
        fadePaint.xfermode = null
        fadePaint.shader = null
        c.restoreToCount(iconsLayer)

        val btnT = if (morph) {
            if (closing) contentAlpha else ((tVisual - 0.18f) / 0.64f).coerceIn(0f, 1f)
        } else 1f
        val btnEase = if (morph && !closing) easeOut(btnT) else btnT
        val btnAlpha = btnEase.coerceIn(0f, 1f)
        val frontPressed = pressCell == FRONT_CELL
        val frontPressScale = if (frontPressed) 1f - 0.055f * pressT else 1f
        if (btnAlpha > 0.01f) {
            c.save()
            if (contentScale != 1f) c.scale(contentScale, contentScale, centerX, cy)
            val btnSizeX = PILL_FRONT_BTN * fx
            val btnSizeY = PILL_FRONT_BTN * fy
            val btnBottom = layoutBottom - PILL_BOTTOM_PAD * fy
            val btnTop = btnBottom - btnSizeY
            val popScale = (if (morph && !closing) 0.90f + 0.10f * btnEase else 1f) * frontPressScale
            val btnCx = centerX
            val btnCy = (btnTop + btnBottom) / 2f
            val hw = btnSizeX * popScale / 2f
            val hh = btnSizeY * popScale / 2f
            cellRect.set(btnCx - hw, btnCy - hh, btnCx + hw, btnCy + hh)
            val btnCorners = frontButtonCorners(rear)
            val btnR = btnCorners.base * popScale
            val btnBr = btnCorners.bottomRight * popScale
            val btnRadii = floatArrayOf(btnR, btnR, btnR, btnR, btnBr, btnBr, btnR, btnR)
            cellPath.reset()
            cellPath.addRoundRect(cellRect, btnRadii, Path.Direction.CW)
            fill.style = Paint.Style.FILL
            fill.alpha = 255
            fill.shader = LinearGradient(
                0f, cellRect.top, 0f, cellRect.bottom,
                argb(0.90f * btnAlpha, 134, 134, 137),
                argb(0.86f * btnAlpha, 112, 112, 115),
                Shader.TileMode.CLAMP,
            )
            c.drawPath(cellPath, fill)
            fill.shader = null
            stroke.style = Paint.Style.STROKE
            stroke.strokeCap = Paint.Cap.BUTT
            stroke.color = argb(0.24f * btnAlpha, 255, 255, 255)
            stroke.strokeWidth = 1.1f * fx
            c.drawPath(cellPath, stroke)
            if (frontPressed) {
                fill.style = Paint.Style.FILL
                fill.color = argb(0.12f * btnAlpha, 255, 255, 255)
                c.drawPath(cellPath, fill)
            }
            val iconSize = min(btnSizeX, btnSizeY) * 0.56f * popScale
            drawSendToFrontIcon(c, btnCx, btnCy, iconSize, btnAlpha, fill, stroke, glyphPaint, cellPath)
            c.restore()
        }

        if (items.isNotEmpty() && contentAlpha > 0.01f) {
            val indicatorAlpha = (1f - (nowMs - lastScrollAt) / SCROLL_INDICATOR_MS.toFloat()).coerceIn(0f, 1f) * contentAlpha
            if (indicatorAlpha > 0.01f) {
                c.save()
                if (contentScale != 1f) c.scale(contentScale, contentScale, centerX, cy)
                val trackTop = layoutTop + PILL_TOP_PAD * fy + 4f * fy
                val trackBottom = layoutBottom - (PILL_CLUSTER_H + PILL_BOTTOM_PAD) * fy - 4f * fy
                val trackH = trackBottom - trackTop
                val contentH = items.size * stepY - PILL_ROW_GAP * fy
                val viewH = PILL_VIEW_H * fy
                if (contentH > viewH && trackH > 0f) {
                    val frac = (viewH / contentH).coerceIn(0.14f, 1f)
                    val thumbH = (trackH * frac).coerceAtLeast(22f * fy)
                    val maxScroll = maxScrollFor(items.size)
                    val pos = if (maxScroll > 0f) (scroll / maxScroll).coerceIn(0f, 1f) else 0f
                    val thumbTop = trackTop + (trackH - thumbH) * pos
                    val ix = centerX - PILL_W * fx / 2f + 10f * fx
                    fill.style = Paint.Style.FILL
                    fill.color = argb(0.42f * indicatorAlpha, 255, 255, 255)
                    c.drawRoundRect(ix - 1.5f * fx, thumbTop, ix + 1.5f * fx, thumbTop + thumbH, 1.5f * fx, 1.5f * fx, fill)
                }
                c.restore()
            }
        }

        val anchorBottom = layoutBottom - (PILL_CLUSTER_H + PILL_BOTTOM_PAD + 8f) * fy
        val toastElapsed = nowMs - toastAt
        if (pressCell != -1 && pressT > 0.01f) {
            val held = nowMs - pillDownAt
            val text = when {
                pressCell == FRONT_CELL -> "Send to front"
                held >= PILL_LONG_PRESS_MS -> if (pressedPinned) "Release to unpin" else "Release to pin"
                else -> pressedLabel ?: ""
            }
            if (text.isNotEmpty()) {
                drawHint(c, text, centerX, anchorBottom, pressT * contentAlpha, 0.92f + 0.08f * pressT, fill, stroke, textPaint, cellRect)
            }
        } else if (toastAt != 0L && toastElapsed in 0L until TOAST_MS) {
            val a = easeOut((toastElapsed / 120f).coerceIn(0f, 1f)) * (1f - easeIn(((toastElapsed - (TOAST_MS - 260)) / 260f).coerceIn(0f, 1f)))
            val sc = 0.92f + 0.08f * easeOut((toastElapsed / 160f).coerceIn(0f, 1f))
            drawHint(c, toastText, centerX, anchorBottom, a * contentAlpha, sc, fill, stroke, textPaint, cellRect)
        }
        c.restore()
    }

    /**
     * Draws a crisp icon depicting a rear-screen mini window transferring onto the tall upright
     * front phone screen so "Send to front" reads unambiguously at a glance.
     */
    private fun drawSendToFrontIcon(
        c: Canvas,
        cx: Float,
        cy: Float,
        size: Float,
        alpha: Float,
        fill: Paint,
        stroke: Paint,
        arrowPaint: Paint,
        path: Path,
    ) {
        val rearW = size * 0.42f
        val rearH = size * 0.31f
        val rearLeft = cx - size * 0.47f
        val rearBottom = cy + size * 0.34f
        val rearTop = rearBottom - rearH
        val rearR = size * 0.075f
        val rearRect = RectF(rearLeft, rearTop, rearLeft + rearW, rearBottom)
        fill.style = Paint.Style.FILL
        fill.shader = null
        fill.color = argb(0.28f * alpha, 255, 255, 255)
        c.drawRoundRect(rearRect, rearR, rearR, fill)
        stroke.style = Paint.Style.STROKE
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.strokeWidth = size * 0.062f
        stroke.color = argb(0.78f * alpha, 255, 255, 255)
        c.drawRoundRect(rearRect, rearR, rearR, stroke)

        val frontW = size * 0.43f
        val frontH = size * 0.78f
        val frontRight = cx + size * 0.47f
        val frontLeft = frontRight - frontW
        val frontTop = cy - size * 0.39f
        val frontBottom = frontTop + frontH
        val frontR = size * 0.105f
        val frontRect = RectF(frontLeft, frontTop, frontRight, frontBottom)
        fill.color = argb(0.14f * alpha, 255, 255, 255)
        c.drawRoundRect(frontRect, frontR, frontR, fill)
        stroke.strokeWidth = size * 0.068f
        stroke.color = argb(0.96f * alpha, 255, 255, 255)
        c.drawRoundRect(frontRect, frontR, frontR, stroke)

        val barHalf = frontW * 0.19f
        val barY = frontBottom - frontH * 0.12f
        stroke.strokeWidth = size * 0.048f
        stroke.color = argb(0.70f * alpha, 255, 255, 255)
        c.drawLine(frontRect.centerX() - barHalf, barY, frontRect.centerX() + barHalf, barY, stroke)

        val startX = rearRect.centerX()
        val startY = rearTop - size * 0.03f
        val tipX = frontRect.centerX() + size * 0.02f
        val tipY = frontTop + frontH * 0.43f
        path.reset()
        path.moveTo(startX, startY)
        path.quadTo(cx - size * 0.08f, frontTop + frontH * 0.12f, tipX, tipY)
        arrowPaint.style = Paint.Style.STROKE
        arrowPaint.strokeCap = Paint.Cap.ROUND
        arrowPaint.strokeJoin = Paint.Join.ROUND
        arrowPaint.strokeWidth = size * 0.072f
        arrowPaint.color = argb(0.98f * alpha, 255, 255, 255)
        c.drawPath(path, arrowPaint)

        val headLen = size * 0.15f
        val dx = tipX - (cx - size * 0.08f)
        val dy = tipY - (frontTop + frontH * 0.12f)
        val len = hypot(dx, dy).coerceAtLeast(1f)
        val ux = dx / len
        val uy = dy / len
        val perpX = -uy
        val perpY = ux
        path.reset()
        path.moveTo(tipX - ux * headLen + perpX * headLen * 0.68f, tipY - uy * headLen + perpY * headLen * 0.68f)
        path.lineTo(tipX, tipY)
        path.lineTo(tipX - ux * headLen - perpX * headLen * 0.68f, tipY - uy * headLen - perpY * headLen * 0.68f)
        c.drawPath(path, arrowPaint)
        stroke.strokeCap = Paint.Cap.BUTT
    }

    /** A small transient label: the app name while pressing, the pin result after release. */
    private fun drawHint(
        c: Canvas,
        text: String,
        cx: Float,
        bottomY: Float,
        alpha: Float,
        scale: Float,
        fill: Paint,
        stroke: Paint,
        textPaint: Paint,
        tmp: RectF,
    ) {
        if (alpha <= 0.01f) return
        val fx = rear.fitX
        val fy = rear.fitY
        val size = 11.5f * fy
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.typeface = Typeface.DEFAULT
        textPaint.textSize = size
        val maxW = PILL_W * fx - 36f * fx
        val shown = ellipsize(textPaint, text, maxW)
        val tw = textPaint.measureText(shown)
        val h = 26f * fy
        val w = (tw + 22f * fx).coerceAtMost(PILL_W * fx - 18f * fx)
        val cy = bottomY - h / 2f
        val hw = w * scale / 2f
        val hh = h * scale / 2f
        tmp.set(cx - hw, cy - hh, cx + hw, cy + hh)
        val r = hh
        fill.style = Paint.Style.FILL
        fill.color = argb(0.94f * alpha, 20, 20, 23)
        c.drawRoundRect(tmp, r, r, fill)
        stroke.style = Paint.Style.STROKE
        stroke.strokeCap = Paint.Cap.BUTT
        stroke.color = argb(0.22f * alpha, 255, 255, 255)
        stroke.strokeWidth = 1f * fx
        c.drawRoundRect(tmp, r, r, stroke)
        drawCenteredText(c, shown, cx, cy, size * scale, alpha, textPaint)
    }

    private fun ellipsize(paint: Paint, text: String, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        val ellipsis = "…"
        val room = maxWidth - paint.measureText(ellipsis)
        if (room <= 0f) return ellipsis
        val n = paint.breakText(text, true, room, null)
        return text.take(n).trimEnd() + ellipsis
    }

    private fun drawIconFit(c: Canvas, bmp: Bitmap, dst: RectF, paint: Paint) {
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        if (bw <= 0f || bh <= 0f) return
        if (bw == bh) {
            c.drawBitmap(bmp, null, dst, paint)
            return
        }
        val side = min(dst.width(), dst.height())
        val w = if (bw >= bh) side else side * bw / bh
        val h = if (bh >= bw) side else side * bh / bw
        val left = dst.centerX() - w / 2f
        val top = dst.centerY() - h / 2f
        iconFit.set(left, top, left + w, top + h)
        c.drawBitmap(bmp, null, iconFit, paint)
    }

    private fun drawCenteredText(
        c: Canvas,
        text: String,
        cx: Float,
        cy: Float,
        size: Float,
        alpha: Float,
        paint: Paint,
        rgb: Int = 0xFFFFFF,
    ) {
        val oldAlign = paint.textAlign
        val oldSize = paint.textSize
        val oldColor = paint.color
        val oldTypeface = paint.typeface
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = size
        paint.typeface = Typeface.DEFAULT
        paint.color = argb(alpha, (rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF)
        val fm = paint.fontMetrics
        c.drawText(text, cx, cy - (fm.ascent + fm.descent) / 2f, paint)
        paint.textAlign = oldAlign
        paint.textSize = oldSize
        paint.color = oldColor
        paint.typeface = oldTypeface
    }

    companion object {
        private const val TAG = "NewRearUiRear"
        private const val MIN_REACH = 7f
        private const val MAX_REACH = 30f
        private const val HALF_H = 96f
        private const val ARM = 13f
        private const val STROKE = 4.5f
        private const val FADE_MS = 160L
        private const val FRAME_MS = 8L
        private const val IDLE_MS = 1_000L
        private const val RETRY_MS = 30_000L

        // The quick-app sidebar: one column of large real app icons on a frosted grey capsule,
        // with the Send to front button at the bottom. Right corners follow the screen bezel
        // (same concentric rule as the top/bottom QS tiles), and left corners match the button radius.
        private const val PILL_W = 168f
        private const val PILL_H = 540f
        private const val PILL_TOP = 16f
        private const val PILL_BOTTOM = 16f
        private const val PILL_RIGHT = ChargeOverlay.MARGIN
        private const val LAYER_W = PILL_W + PILL_RIGHT + 4f
        private const val PILL_ICON = 132f
        private const val PILL_CELL_H = PILL_ICON
        private const val PILL_ROW_GAP = 14f
        private const val PILL_TOP_PAD = 18f
        private const val PILL_BOTTOM_PAD = 18f
        private const val PILL_FRONT_BTN = 132f
        private const val PILL_CLUSTER_H = PILL_FRONT_BTN
        private const val PILL_VIEW_H = PILL_H - PILL_TOP_PAD - PILL_BOTTOM_PAD
        private const val PILL_BADGE_R = 10f
        private const val FRONT_CELL = -3

        /** How far in the finger must travel before a hold can open the sidebar (further than Back). */
        private const val OPEN_TRAVEL = 110f
        /** How long the finger must stay past [OPEN_TRAVEL] to open the sidebar. */
        private const val OPEN_HOLD_MS = 420L
        private const val PILL_OPEN_STIFFNESS = 260f
        private const val PILL_OPEN_DAMPING = 0.94f
        private const val PILL_OPEN_INIT_VEL = 6.0f
        private const val PILL_CLOSE_STIFFNESS = 205f
        private const val PILL_CLOSE_DAMPING = 0.96f
        private const val PILL_CLOSE_INIT_VEL = 3.6f
        private const val PILL_SPRING_EPS = 0.0008f
        private const val BLUR_PX = 44f
        private const val PILL_SCROLL_SLOP = 8f
        private const val PILL_LONG_PRESS_MS = 420L
        private const val PRESS_MS = 130L
        private const val FLING_MIN = 0.10f
        private const val FLING_MAX = 5.0f
        private const val FLING_STOP = 0.012f
        private const val FLING_TAU_MS = 150f
        private const val SPRING_MS = 70f
        private const val OVERSCROLL = 0.28f
        private const val SCROLL_INDICATOR_MS = 700L
        private const val TOAST_MS = 1_200L

        internal data class CapsuleCorners(
            val left: Float,
            val right: Float,
            val marginRightPx: Float,
            val btnRadiusPx: Float,
        )

        /**
         * Left corners match the bottom Send to front button's corner radius; right corners match
         * the display's physical corner minus the right edge margin (same concentric formula as
         * top-right and bottom-right Control Centre QS tiles).
         */
        internal fun capsuleCorners(rear: RearGeometry): CapsuleCorners {
            val fx = rear.fitX
            val fy = rear.fitY
            val minScale = min(fx, fy)
            val finalHalfW = PILL_W * fx * 0.5f
            val finalHalfH = PILL_H * fy * 0.5f
            val maxR = min(finalHalfW, finalHalfH)
            val btnRadiusPx = min(PILL_FRONT_BTN * fx, PILL_FRONT_BTN * fy) * 0.25f
            val leftCorner = btnRadiusPx.coerceIn(0f, maxR)
            val marginRightPx = PILL_RIGHT * minScale
            val rightCorner = (rear.cornerPx - marginRightPx).coerceIn(leftCorner, maxR)
            return CapsuleCorners(left = leftCorner, right = rightCorner, marginRightPx = marginRightPx, btnRadiusPx = btnRadiusPx)
        }

        internal data class ButtonCorners(
            val base: Float,
            val bottomRight: Float,
        )

        /**
         * The Send to front button keeps [CapsuleCorners.left] on its inner/left corners and uses the
         * concentric screen corner radius (`outer - bottomPad`) on its bottom-right corner.
         */
        internal fun frontButtonCorners(rear: RearGeometry): ButtonCorners {
            val capsule = capsuleCorners(rear)
            val minScale = min(rear.fitX, rear.fitY)
            val maxBtnR = min(PILL_FRONT_BTN * rear.fitX, PILL_FRONT_BTN * rear.fitY) * 0.5f
            val concentricBr = (capsule.right - PILL_BOTTOM_PAD * minScale).coerceIn(capsule.left, maxBtnR)
            return ButtonCorners(base = capsule.left, bottomRight = concentricBr)
        }

        /**
         * How far to a Back, by EdgeGestures' rule: the travel left beyond the travel up or down,
         * over BACK_TRAVEL. At 1 or more the lift is Back.
         */
        fun progress(fromX: Float, fromY: Float, x: Float, y: Float): Float =
            ((fromX - x) - abs(y - fromY)).coerceAtLeast(0f) / EdgeGestures.BACK_TRAVEL

        private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
        private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
            val u = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
            return u * u * (3f - 2f * u)
        }
        private fun easeOut(t: Float): Float = 1f - (1f - t) * (1f - t) * (1f - t)
        private fun easeIn(t: Float): Float = t * t * t

        private fun argb(a: Float, r: Int, g: Int, b: Int) =
            ((a.coerceIn(0f, 1f) * 255).toInt() shl 24) or (r shl 16) or (g shl 8) or b

        private fun now() = android.os.SystemClock.uptimeMillis()
    }
}
