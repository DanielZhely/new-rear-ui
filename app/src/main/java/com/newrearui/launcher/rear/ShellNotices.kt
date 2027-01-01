package com.newrearui.launcher.rear

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import android.view.Surface
import android.view.SurfaceControl
import com.newrearui.launcher.data.GlassElementKey
import com.newrearui.launcher.data.GlassElementOverride
import com.newrearui.launcher.data.GlassStyle
import com.newrearui.launcher.data.MaterialYouPalette
import com.newrearui.launcher.data.PanelTheme
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * The notifications over a guest or the panel, whichever page it is on, drawn and driven by the
 * shell service, as ShellControlCenter is the control centre: [touch] takes the top edge's right half and every finger while it is down,
 * and the sheet is a ShellOverlay with the live blur and the blocker. What is on it is a
 * NoticeShade's rows. The list is the app's (NotificationRelay through BackNotices, whole, with
 * every change); a row swiped away goes back by [onDismissed].
 *
 * [pop] is the other half: one notification as it arrives, a banner over the top of the rear that
 * slides in and leaves by itself, on a trusted layer of its own so touches go through it to the app.
 *
 * THREADING as ShellControlCenter's: [lock] guards the model, [touch] runs on the reader thread,
 * the overlay's render thread reads under [lock] once a frame, [clock] runs begin() and end().
 */
class ShellNotices(
    private val layerStack: () -> Int,
    private val geometry: () -> RearGeometry,
    private val onDismissed: (String) -> Unit,
    private val onProgress: (Float) -> Unit,
    /** The back's lock is on and their words are not to show (BackLock, PanelConfig.lockedNoticeText). */
    private val redact: () -> Boolean = { false },
    /** A row tapped while its words are hidden: ask for the code. */
    private val onLockedTap: () -> Unit = {},
    /** Whether the rear is lit: a banner's time starts once there is a screen to see it come in on. */
    private val lit: () -> Boolean = { true },
    /** Resolves a typeface lazily if the shade is pulled before the sheet initialized [face]. */
    private val onNeedFace: () -> PanelType.Face? = { null },
    /** Tactile feedback for pull threshold, dismiss, clear-all, and shade actions. */
    private val onHaptic: (HapticCue) -> Unit = {},
) {

    /** How long a banner stays, in and out apart (PanelConfig.noticeBannerSeconds). */
    @Volatile var bannerHoldMs = BannerTime.DEFAULT_HOLD_MS

    /** [item] as the back may show it now: whose it is, and "New notification" while [redact]. */
    private fun shown(item: NoticeShade.Item): NoticeShade.Item =
        if (redact()) item.copy(title = LOCKED_NOTICE, text = "")
        else if (!com.newrearui.launcher.data.NoticePrivacy.allowsBody(privacyConfig, item.pkg)) item.copy(text = "")
        else item

    @Volatile private var privacyConfig = com.newrearui.launcher.data.PanelConfig.DEFAULT

    /** Apply privacy to existing rows too; a banner containing old text disappears at once. */
    fun privacy(config: com.newrearui.launcher.data.PanelConfig) {
        val previous = privacyConfig
        privacyConfig = config
        if (previous.showNotificationText != config.showNotificationText ||
            previous.privateNotificationPackages != config.privateNotificationPackages) {
            overlay?.changed()
            banner.gone()
        }
    }
    private val lock = Any()
    private val model by lazy { NoticeShade(geometry().cutoutUnits) }
    private var owns = false
    private var downY = 0f
    @Volatile private var up = false
    private var beginPending = false
    @Volatile private var overlay: ShellOverlay? = null
    private val making = Any()
    @Volatile private var face: PanelType.Face? = null
    @Volatile private var looks = Looks(NoticeCard.Look(PanelTheme.GLASS, 0xFFFFFFFF.toInt(), 0xFF1D1F21.toInt(), SheetTint.of(true, null)))
    private var shutCheck: ScheduledFuture<*>? = null
    @Volatile private var icons: Map<String, Bitmap> = emptyMap()
    private val iconCache = HashMap<String, Bitmap>()

    private val clock = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "notices-clock").apply { isDaemon = true }
    }

    /** Up, or on its way: for the touch reader to read with no lock. */
    val isUp: Boolean get() = up
    val isSideAnimating: Boolean get() = synchronized(lock) { up && model.isSideAnimating(SystemClock.uptimeMillis()) }

    @Volatile var swapTopPulls = false
    @Volatile var onSwitchToControlCenter: ((Float) -> Unit)? = null

    val bannerTouchActive: Boolean get() = banner.isTouchActive

    fun touchBanner(event: RearTouches.Event): Boolean = banner.touch(event)

    /** The panel's face; nothing opens before it is known. The first one makes the sheet. */
    fun face(f: PanelType.Face) {
        face = f
        overlayOrNull()?.changed()
    }

    /** The notifications' look as it is: for a button drawn as theirs elsewhere (ShotPolaroid's bin). */
    fun lookNow(): NoticeCard.Look = looks.base

    /** One immutable snapshot per theme update. The renderer uses identity to skip unchanged layers. */
    internal class Looks(
        val base: NoticeCard.Look,
        elements: Map<String, GlassElementOverride> = emptyMap(),
        val seeThrough: Boolean = false,
    ) {
        private fun resolve(ov: GlassElementOverride?): NoticeCard.Look {
            if (ov == null || (!ov.custom && (ov.enabled || !base.glassEnabled))) return base
            val enabled = base.glassEnabled && ov.enabled
            val style = if (ov.custom) ov.style else base.style
            return NoticeCard.Look(base.theme, base.text, base.ground, SheetTint.of(base.theme.isGlass && enabled, style),
                base.palette, style, enabled, bodyColor = base.bodyColor)
        }

        val banner = resolve(elements[GlassElementKey.NOTIF_BANNER])
        val clear = resolve(elements[GlassElementKey.NOTIF_CLEAR])
        private val rows = Array(4) { resolve(elements[GlassElementKey.notifSlot(it)]) }
        fun row(index: Int): NoticeCard.Look = rows.getOrNull(index) ?: base
    }

    /** The panel's theme, Glass settings' style, Material You palette, and notification colours. */
    fun theme(
        theme: PanelTheme,
        style: GlassStyle?,
        text: Int,
        ground: Int,
        palette: MaterialYouPalette = MaterialYouPalette.DEFAULT,
        glassEnabled: Boolean = true,
        seeThrough: Boolean = false,
        elements: Map<String, GlassElementOverride> = emptyMap(),
        bodyText: Int? = null,
    ) {
        val base = NoticeCard.Look(theme, text, ground, SheetTint.of(theme.isGlass && glassEnabled, style), palette, style, glassEnabled, bodyColor = bodyText)
        looks = Looks(base, elements, seeThrough)
        overlay?.changed()
    }

    /** The whole list, newest first, as [encode] wrote it. Any thread. */
    fun items(bundle: Bundle?): List<NoticeShade.Item> {
        val list = decode(bundle)
        synchronized(iconCache) {
            iconCache.keys.retainAll(list.mapTo(HashSet()) { it.pkg })
            for (item in list) if (item.pkg !in iconCache) {
                bundle?.getByteArray(ICON + item.pkg)?.let { bytes ->
                    runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()?.let { iconCache[item.pkg] = it }
                }
            }
            icons = HashMap(iconCache)
        }
        synchronized(lock) { model.items(list) }
        banner.retainActive(list)
        overlay?.changed()
        return list
    }

    /** See ShellControlCenter.touch: the same, for the top edge's other half. */
    private var switchTapPending = false
    private var switchDownX = 0f
    private var switchDownY = 0f

    fun touch(e: RearTouches.Event, actions: List<EdgeGestures.Action>, opens: () -> Boolean): List<EdgeGestures.Action> {
        val effects = ArrayList<NoticeShade.Effect>()
        val rest = ArrayList<EdgeGestures.Action>()
        var begin = false
        var heal = false
        synchronized(lock) {
            val now = e.atMs
            model.swapTopPulls = swapTopPulls
            if (e is RearTouches.Down) {
                downY = e.y
                if (up && !beginPending && overlay?.up != true) {
                    Log.w(TAG, "notices: their layers are gone — shut")
                    up = false; model.reset(); stopTimers()
                }
                val switching = up && model.shown(now) && ControlCenter.startsPull(e.x, e.y, geometry().cutoutUnits, swapped = swapTopPulls)
                switchTapPending = switching
                if (switching) {
                    switchDownX = e.x; switchDownY = e.y
                }
                owns = up && model.shown(now) && !switching
                if (owns) model.fingerDown(e.x, e.y, now)
                // Shut, with its layers still up and no check left to come: whatever led here,
                // the blocker must not stay over the rear. The next finger takes it away.
                if (up && !beginPending && model.isShut(now)) heal = true
            }
            for (a in actions) when (a) {
                is EdgeGestures.Action.NoticePullStart -> {
                    switchTapPending = false
                    if (!owns && opens()) {
                        val f = face ?: onNeedFace()?.also { face = it }
                        val o = if (f != null) (overlay ?: overlayOrNull()) else null
                        if (f != null && o != null) {
                            stopTimers()
                            model.beginPull(downY, a.y, now)
                            if (!up || o.up != true) { up = true; begin = true; beginPending = true }
                        }
                    }
                }
                is EdgeGestures.Action.NoticePullMove -> {
                    switchTapPending = false
                    model.movePull(a.y, now)
                }
                is EdgeGestures.Action.NoticePullEnd -> effects += model.endPull(a.y, now)
                is EdgeGestures.Action.PullEnd, is EdgeGestures.Action.SlideEnd, EdgeGestures.Action.Cancel -> {
                    if (a == EdgeGestures.Action.Cancel) switchTapPending = false
                    rest += a
                }
                else -> if (!owns) rest += a
            }
            if (owns) when (e) {
                is RearTouches.Move -> effects += model.fingerMove(e.x, e.y, now)
                is RearTouches.Up -> { effects += model.fingerUp(e.x, e.y, now); owns = false }
                else -> Unit
            } else if (e is RearTouches.Up && switchTapPending && up && model.shown(now)) {
                switchTapPending = false
                if (kotlin.math.hypot((e.x - switchDownX).toDouble(), (e.y - switchDownY).toDouble()) <= 24.0) {
                    model.fingerDown(switchDownX, switchDownY, now)
                    effects += model.fingerUp(e.x, e.y, now)
                }
            }
        }
        if (begin) { open(); banner.leave() }
        if (heal) {
            Log.w(TAG, "notices: shut, with the blocker still up — taken away")
            runCatching { clock.execute { endIfShut() } }
        }
        if (synchronized(lock) { up }) overlay?.changed()
        effects.forEach(::carryOut)
        return rest
    }

    /** Shut at once, no settle (the rear going dark, the guest going), the banner with it. */
    /**
     * The back's lock came on or went: what is up drawn again now, its words hidden or shown — a
     * list left on screen as the phone locked kept showing them, since nothing else asked for a
     * frame (the owner, 2026-11-09). A banner up as it locks goes.
     */
    fun lockChanged() {
        overlay?.changed()
        // At once, not faded: its words are not to be read on a locked back, not for a moment.
        if (redact()) banner.gone()
    }

    fun openBySlide(dir: Float) {
        var begin = false
        synchronized(lock) {
            val f = face ?: onNeedFace()?.also { face = it }
            val o = if (f != null) (overlay ?: overlayOrNull()) else null
            if (f == null || o == null) return
            stopTimers()
            model.slideIn(dir, SystemClock.uptimeMillis())
            if (!up || o.up != true) { up = true; begin = true; beginPending = true }
        }
        if (begin) { open(); banner.leave() }
        overlay?.changed()
    }

    /** [bannerLeaves]: the rear is still lit (the panel only let go of it), so the banner goes as it goes by itself. */
    fun closeNow(why: String, sync: Boolean = false, bannerLeaves: Boolean = false) {
        if (bannerLeaves) banner.leave(unseenStays = true) else banner.gone()
        val o = synchronized(lock) {
            if (!up) return
            Log.i(TAG, "notices: shut — $why")
            up = false
            model.reset()
            stopTimers()
            overlay
        } ?: return
        if (sync) runCatching { o.end() } else runCatching { clock.execute { runCatching { o.end() } } }
    }

    private fun open() {
        val o = overlay
        if (o == null) { synchronized(lock) { up = false; beginPending = false; model.reset() }; return }
        val queued = runCatching {
            clock.execute {
                val ok = synchronized(lock) { up } && runCatching { o.begin() }.getOrElse {
                    Log.w(TAG, "notices: begin threw: ${it.message}"); false
                }
                synchronized(lock) {
                    beginPending = false
                    if (!ok) {
                        if (up) Log.i(TAG, "notices: could not come up — the pull does nothing")
                        up = false; model.reset(); stopTimers()
                    }
                }
                if (!ok) runCatching { o.end() }
            }
        }.isSuccess
        if (!queued) synchronized(lock) { up = false; beginPending = false; model.reset() }
    }

    private fun overlayOrNull(): ShellOverlay? {
        overlay?.let { return it }
        synchronized(making) {
            overlay?.let { return it }
            val made = runCatching { ShellOverlay(layerStack(), geometry(), "notices", "notices", Drawing(), z = ShellLayer.Z_PANES, captureBackdrop = true) }
                .onFailure { Log.w(TAG, "notices: no sheet: ${it.message}") }.getOrNull() ?: return null
            made.onProgress = onProgress
            overlay = made
            return made
        }
    }

    private fun carryOut(effect: NoticeShade.Effect) {
        when (effect) {
            is NoticeShade.Effect.Dismissed -> {
                runCatching { onDismissed(effect.key) }.onFailure { Log.w(TAG, "notices: dismiss: ${it.message}") }
                // The last one gone, there is nothing to stay open for.
                runCatching {
                    clock.schedule({
                        val shut = synchronized(lock) {
                            if (up && model.count == 0) model.close(SystemClock.uptimeMillis()) else emptyList()
                        }
                        shut.forEach(::carryOut)
                        overlay?.changed()
                    }, NoticeShade.FLY_MS, TimeUnit.MILLISECONDS)
                }
            }
            is NoticeShade.Effect.Tapped -> {
                onHaptic(HapticCue.CLICK)
                if (redact()) runCatching { onLockedTap() }
            }
            is NoticeShade.Effect.ClearedAll -> {
                for (key in effect.keys) {
                    runCatching { onDismissed(key) }.onFailure { Log.w(TAG, "notices: dismiss: ${it.message}") }
                }
                // Shut once the last has risen away.
                runCatching {
                    clock.schedule({
                        val shut = synchronized(lock) {
                            if (up && model.count == 0) model.close(SystemClock.uptimeMillis()) else emptyList()
                        }
                        shut.forEach(::carryOut)
                        overlay?.changed()
                    }, (effect.doneAtMs - SystemClock.uptimeMillis()).coerceAtLeast(0L), TimeUnit.MILLISECONDS)
                }
            }
            is NoticeShade.Effect.ShutAt -> synchronized(lock) {
                shutCheck?.cancel(false)
                val delay = (effect.atMs - SystemClock.uptimeMillis()).coerceAtLeast(0L) + SHUT_GRACE_MS
                shutCheck = runCatching { clock.schedule({ endIfShut() }, delay, TimeUnit.MILLISECONDS) }.getOrNull()
            }
            is NoticeShade.Effect.SwitchToControlCenter -> runCatching {
                onSwitchToControlCenter?.invoke(effect.dir)
            }.onFailure { Log.w(TAG, "notices: switch to control centre: ${it.message}") }
        }
    }

    private fun endIfShut() {
        val o = synchronized(lock) {
            if (!up || !model.isShut(SystemClock.uptimeMillis())) return
            up = false
            model.reset()
            stopTimers()
            overlay
        } ?: return
        runCatching { o.end() }.onFailure { Log.w(TAG, "notices: end failed: ${it.message}") }
    }

    private fun stopTimers() {
        shutCheck?.cancel(false); shutCheck = null
    }

    /** One line, cut to [width]. */
    private fun fit(text: String, paint: TextPaint, width: Float): String =
        TextUtils.ellipsize(text.replace('\n', ' '), paint, width, TextUtils.TruncateAt.END).toString()

    private fun newCard() = NoticeCard({ face }, { geometry().let { it.cornerPx / it.fitX } }, { icons[it] })

    private inner class Drawing : ShellOverlay.Content {
        private var rows: List<NoticeShade.Row> = emptyList()
        private var clear: NoticeShade.Clear? = null
        private var empty = false
        private var moving = false
        private var frameMotion = 0f
        private var sideOffsetX = 0f
        private var sideAlpha = 1f
        private var sideSliding = false
        private var sideDimOut = -1f

        override fun frame(): Float = synchronized(lock) {
            val now = SystemClock.uptimeMillis()
            rows = model.rows(now, visibleOnly = true)
            clear = model.clear(now)
            empty = model.showsEmpty()
            frameMotion = model.motionProgress(now)
            moving = model.moving(now) || model.isMotionAnimating() || (clear?.alpha ?: 1f) < 1f
            sideOffsetX = model.sideOffsetX(now)
            sideAlpha = model.sideAlpha(now)
            sideSliding = model.isSideAnimating(now)
            sideDimOut = if (model.isSideSlidingOut(now)) model.sideDimOut(now) else -1f
            model.progress(now)
        }

        override fun dimProgress(): Float = sideDimOut

        override fun painter(): ShellOverlay.Painter {
            // Each configurable slot keeps its own glass material cache. Reconfiguring
            // one painter for every row evicted all lenses whenever overrides differed.
            val cards = Array(5) { newCard() }
            val clearCard = newCard()
            val emptyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
            var emptyFace: PanelType.Face? = null
            var backdropAt = 0L
            val rect = RectF()
            return ShellOverlay.Painter { canvas, progress ->
                val f = face ?: return@Painter false
                val rear = geometry()
                val o = overlay
                val frameLooks = looks
                val bgNode = if (frameLooks.seeThrough) {
                    o?.backdropNode ?: o?.blurredBackdropNode
                } else {
                    o?.blurredBackdropNode ?: o?.backdropNode
                }
                val now = SystemClock.uptimeMillis()
                if (bgNode != null && backdropAt == 0L) backdropAt = now
                val backdropBlend = if (backdropAt == 0L) 1f
                    else Tween.easeInOut(((now - backdropAt) / 120f).coerceIn(0f, 1f))
                val bgLum = o?.backdropLuminance
                val bgMean = o?.backdropMeanLuminance ?: 0.5f
                for ((i, card) in cards.withIndex()) {
                    card.beginFrame(bgNode, bgLum, bgMean, rear.fitX, rear.fitY, frameLooks.row(i).style,
                        backdropBlend = backdropBlend)
                }
                clearCard.beginFrame(bgNode, bgLum, bgMean, rear.fitX, rear.fitY, frameLooks.clear.style,
                    backdropBlend = backdropBlend)
                // Interactive 1:1 under the finger, velocity-driven spring with subtle elastic breath on release.
                val motionP = if (sideSliding) 1f else frameMotion
                val arriveAlpha = if (sideSliding) 1f else Tween.easeInOut(Arrival.of(motionP))
                val arriveMotion = if (sideSliding) 1f else Arrival.motion(motionP)
                val left = rear.cutoutUnits + NoticeShade.MARGIN
                val right = NoticeShade.RIGHT
                val alphaLayer = if (sideSliding && sideAlpha < 0.999f) {
                    canvas.saveLayerAlpha(null, (sideAlpha.coerceIn(0f, 1f) * 255).toInt())
                } else {
                    canvas.save()
                }
                if (sideSliding && sideOffsetX != 0f) canvas.translate(sideOffsetX, 0f)
                if (empty) {
                    if (f !== emptyFace) { f.set(emptyPaint, PanelType.BODY); emptyFace = f }
                    emptyPaint.textSize = 30f * f.scale
                    val look = frameLooks.base
                    emptyPaint.color = RearThemeLook.noticeText(look.theme, look.palette, look.text)
                    emptyPaint.alpha = (180 * arriveAlpha).toInt()
                    val cx = (geometry().cutoutUnits + com.newrearui.launcher.Panel.WIDTH) / 2f
                    val fm = emptyPaint.fontMetrics
                    val cy = com.newrearui.launcher.Panel.HEIGHT / 2f - (fm.ascent + fm.descent) / 2f
                    canvas.save()
                    val emptyScale = (0.88f + 0.12f * arriveMotion).coerceIn(0.84f, 1.035f)
                    canvas.translate(0f, -(1f - arriveMotion) * 120f)
                    canvas.scale(emptyScale, emptyScale, cx, cy)
                    canvas.drawText("No notifications", cx, cy, emptyPaint)
                    canvas.restore()
                }
                for (r in rows) {
                    val idx = r.index
                    val card = cards[idx.coerceAtMost(cards.lastIndex)]
                    val delay = (idx.coerceAtMost(4)) * 0.03f
                    val denom = (1f - Arrival.FADE_FROM - delay).coerceAtLeast(0.05f)
                    val rawCard = (motionP - Arrival.FADE_FROM - delay) / denom
                    val cardAlphaRaw = if (sideSliding) 1f else rawCard.coerceIn(0f, 1f)
                    val cardMotion = if (sideSliding) 1f else when {
                        rawCard <= 0f -> 0f
                        rawCard <= 1f -> rawCard
                        else -> 1f + 0.16f * kotlin.math.tanh(((rawCard - 1f) / 0.22f).toDouble()).toFloat()
                    }
                    val alpha = Tween.easeInOut(cardAlphaRaw) * r.alpha
                    if (alpha <= 0.004f || r.height < 1f) continue
                    val cardYOffset = -(1f - cardMotion) * 168f
                    val drawTop = r.top + cardYOffset
                    if (drawTop > com.newrearui.launcher.Panel.HEIGHT || drawTop + r.height < 0f) continue
                    canvas.save()
                    // Whole as it goes, not squashed: its place closes under it while it fades.
                    canvas.translate(r.dx, drawTop)
                    val s = if (cardMotion <= 1f) 0.88f + 0.12f * cardMotion else 1f + (cardMotion - 1f) * 0.24f
                    canvas.scale(s, s, (left + right) / 2f, NoticeShade.ROW_H / 2f)
                    rect.set(left, 0f, right, NoticeShade.ROW_H)
                    val rowLook = frameLooks.row(idx)
                    card.draw(canvas, rect, shown(r.item), alpha, square = false, screenTop = drawTop, look = rowLook)
                    canvas.restore()
                }
                clear?.let { c ->
                    clearCard.drawClear(canvas, NoticeShade.Clear(c.cx, c.cy, c.size, c.alpha * arriveAlpha), frameLooks.clear)
                }
                canvas.restoreToCount(alphaLayer)
                moving || sideSliding || backdropBlend < .999f
            }
        }
    }

    /** [item] as it arrives: the banner over the top of the app. Any thread. */
    fun pop(item: NoticeShade.Item) = banner.show(item)

    private data class BannerDragFrame(
        val x: Float,
        val y: Float,
        val alpha: Float,
        val settling: Boolean,
        val finished: Boolean = false,
    )

    private val banner = Banner()

    /**
     * The banner: in, held, out by itself, on a thread of its own that lives only while it shows.
     * Trusted and so touch-transparent: the app under it goes on being used.
     */
    private inner class Banner {
        /** Guards what follows, and what the thread sleeps on: a change wakes it for its first frame. */
        private val state = Object()
        private var item: NoticeShade.Item? = null
        private var shownAt = 0L
        private var thread: Thread? = null
        private var revision = 0L
        /** How long this one is held: the setting as it came up, so a change mid-banner cannot jump it. */
        private var holdMs = BannerTime.DEFAULT_HOLD_MS
        /** Up but not yet seen: its clock starts at its first frame on a lit rear ([run]). */
        private var fresh = false
        /** The one [item] is taking the place of, and since when (uptime): turned out as [item] turns in. */
        private var before: NoticeShade.Item? = null
        private var turnedAt = 0L
        @Volatile private var touchBounds: NoticeBannerTouch.Bounds? = null
        private val touch = NoticeBannerTouch()
        private var touchKey: String? = null
        private var dragging = false
        private var touchStartedAt = 0L
        private var dragX = 0f
        private var dragY = 0f
        private var settling = false
        private var settleExit = false
        private var exiting = false
        private var settleStartedAt = 0L
        private var settleFromX = 0f
        private var settleFromY = 0f
        private var settleToX = 0f
        private var settleToY = 0f

        val isTouchActive: Boolean get() = touch.isActive

        fun touch(event: RearTouches.Event): Boolean {
            var dismissKey: String? = null
            val consumed = synchronized(state) {
                val result = touch.feed(event, touchBounds)
                if (event is RearTouches.Down) {
                    touchKey = if (result.consumed) item?.key else null
                    if (touchKey != null) {
                        dragging = true
                        touchStartedAt = SystemClock.uptimeMillis()
                        dragX = 0f
                        dragY = 0f
                        settling = false
                    }
                    state.notifyAll()
                } else if (result.consumed) {
                    if (touchKey != null && item?.key == touchKey) {
                        dragX = result.offsetX
                        dragY = result.offsetY
                        if (event is RearTouches.Up) {
                            val now = SystemClock.uptimeMillis()
                            if (dragging) shownAt += now - touchStartedAt
                            dragging = false
                            touchStartedAt = 0L
                            touchBounds = null
                            when {
                                result.dismiss -> {
                                    beginSettle(exit = true, toX = if (dragX < 0f) -com.newrearui.launcher.Panel.WIDTH.toFloat() else com.newrearui.launcher.Panel.WIDTH.toFloat(), toY = dragY)
                                    dismissKey = touchKey
                                }
                                result.hide -> beginSettle(exit = true, toX = dragX, toY = -BANNER_H * 2f)
                                else -> beginSettle(exit = false, toX = 0f, toY = 0f)
                            }
                        }
                    }
                    if (event is RearTouches.Up) touchKey = null
                    state.notifyAll()
                } else if (event is RearTouches.Up) {
                    touchKey = null
                }
                result.consumed
            }
            dismissKey?.let { key ->
                runCatching { onDismissed(key) }
                    .onFailure { Log.w(TAG, "notices: banner dismiss: ${it.message}") }
            }
            return consumed
        }

        private fun beginSettle(exit: Boolean, toX: Float, toY: Float) {
            settling = true
            settleExit = exit
            exiting = exit
            settleStartedAt = SystemClock.uptimeMillis()
            settleFromX = dragX
            settleFromY = dragY
            settleToX = toX
            settleToY = toY
        }

        private fun dragFrame(now: Long): BannerDragFrame = synchronized(state) {
            if (!settling) return@synchronized BannerDragFrame(dragX, dragY, 1f, false)
            val progress = ((now - settleStartedAt).toFloat() / DRAG_SETTLE_MS).coerceIn(0f, 1f)
            val eased = Spring.unit(progress)
            val x = settleFromX + (settleToX - settleFromX) * eased
            val y = settleFromY + (settleToY - settleFromY) * eased
            if (progress >= 1f) {
                settling = false
                if (settleExit) {
                    BannerDragFrame(x, y, 0f, false, finished = true)
                } else {
                    dragX = 0f
                    dragY = 0f
                    BannerDragFrame(0f, 0f, 1f, false)
                }
            } else {
                dragX = x
                dragY = y
                BannerDragFrame(x, y, if (settleExit) 1f - progress else 1f, true)
            }
        }

        fun show(next: NoticeShade.Item) {
            if (face == null) return
            synchronized(state) {
                revision++
                resetTouchLocked()
                val wasExiting = exiting
                dragging = false
                touchStartedAt = 0L
                dragX = 0f
                dragY = 0f
                settling = false
                settleExit = false
                exiting = false
                val now = SystemClock.uptimeMillis()
                when {
                    // Not yet seen: the newer one comes in in its place.
                    !wasExiting && item != null && fresh -> Unit
                    // Already fully in: this one takes its place without going out first.
                    // Its words and its icon turn to the new one's, as a track's name does: what
                    // differs, and only that (NoticeCard.draw).
                    !wasExiting && item != null && now - shownAt in BannerTime.IN_MS until BannerTime.IN_MS + holdMs -> {
                        holdMs = bannerHoldMs
                        shownAt = now - BannerTime.IN_MS
                        // One already turning in is what leaves: a third in a burst starts from it.
                        before = item
                        turnedAt = now
                    }
                    else -> { holdMs = bannerHoldMs; shownAt = now; fresh = true; before = null }
                }
                item = next
                if (thread == null) startLocked() else state.notifyAll()
            }
        }

        private fun startLocked() {
            val requested = revision
            val renderer = Thread({ run(requested) }, "notice-banner").apply { isDaemon = true }
            thread = renderer
            renderer.start()
        }

        private fun resetTouchLocked() {
            touchBounds = null
            touchKey = null
            touch.reset()
        }

        fun retainActive(active: List<NoticeShade.Item>) {
            synchronized(state) {
                val current = item ?: return
                // A swipe on the rear already owns its exit animation.
                if (!exiting && active.none { it.key == current.key }) gone()
                if (before != null && active.none { it.key == before?.key }) before = null
            }
        }

        /** Gone at once: the rear going dark, the panel hidden. */
        fun gone() {
            synchronized(state) {
                item = null
                before = null
                dragging = false
                settling = false
                settleExit = false
                exiting = false
                thread?.interrupt()
                thread = null
                resetTouchLocked()
            }
        }

        /** Out now, as it goes by itself, from wherever it is: the list pulled over it, the back locking. */
        /**
         * [unseenStays]: one not yet seen is left to come in. A panel just woken for it can say it is
         * asleep for a moment on its way up (seen right after an install, 2026-11-23), and that took
         * the banner it was woken for.
         */
        fun leave(unseenStays: Boolean = false) {
            synchronized(state) {
                if (item == null) return
                if (fresh && unseenStays) return
                // Never seen: nothing to take away in front of anybody.
                if (fresh) { gone(); return }
                val now = SystemClock.uptimeMillis()
                shownAt = BannerTime.leavingAt(now, now - shownAt, holdMs)
                state.notifyAll()
            }
        }

        private fun run(requested: Long) {
            var handled = requested
            var sc: SurfaceControl? = null
            var surface: Surface? = null
            var blocker: SurfaceControl? = null
            var blockerSurface: Surface? = null
            var feed: ShellOverlay.LiveBackdrop? = null
            try {
                val rear = geometry()
                val height = Math.round(BANNER_H * rear.fitY)
                sc = ShellLayer.create("notice-banner", layerStack(), ShellLayer.Z_BANNER, rear.widthPx, height, trusted = true, visible = false, alpha = 0f)
                blocker = ShellLayer.create(
                    "notice-banner-blocker", layerStack(), ShellLayer.Z_BANNER - 1,
                    rear.widthPx, height, trusted = false, visible = false,
                )
                blockerSurface = Surface(blocker)
                val clear = blockerSurface.lockCanvas(null)
                try { clear.drawColor(0, PorterDuff.Mode.CLEAR) } finally { blockerSurface.unlockCanvasAndPost(clear) }
                surface = Surface(sc)
                val card = newCard()
                val rect = RectF()
                var drawn: NoticeShade.Item? = null
                var drawnLook: NoticeCard.Look? = null
                var placedX = Float.NaN
                var placedY = Float.NaN
                var alpha = -1f
                val madeAt = SystemClock.uptimeMillis()
                var turning = false
                var usingCapture = false
                while (!Thread.currentThread().isInterrupted) {
                    val (it, was, turn) = synchronized(state) {
                        if (thread !== Thread.currentThread()) return
                        handled = revision
                        val t = BannerTime.turn(SystemClock.uptimeMillis() - turnedAt)
                        if (t >= 1f) before = null
                        Triple(item, before, t)
                    }
                    if (it == null) break
                    val l = looks.banner
                    val glass = l.surfaceTheme.isGlass
                    if (glass && feed == null) {
                        feed = ShellOverlay.LiveBackdrop(
                            capture = {
                                val exclude = (ShellOverlay.snapshotActiveLayers() + listOfNotNull(sc, blocker)).distinct()
                                ShellOverlay.captureBackdropOnce(exclude, makeBlurred = false, dim = 0f)
                            },
                            wake = { synchronized(state) { state.notifyAll() } },
                        )
                    } else if (!glass && feed != null) {
                        feed.close()
                        feed = null
                    }
                    val refreshed = feed?.advance() == true
                    val frame = feed?.current
                    if (refreshed || it !== drawn || l !== drawnLook || was != null || turning) {
                        // Once more after the turn ends: the last frame is the new one alone.
                        turning = was != null
                        val bannerGlass = l.surfaceTheme.isGlass
                        // Where the panel's own strip stood: off the top and right edges under
                        // ORIGINAL, a pane inside the glass's margin under GLASS.
                        val left = rear.cutoutUnits + NoticeShade.MARGIN
                        val rounded = l.theme.isGlass || l.theme.isModernFlat
                        if (rounded) rect.set(left, NoticeCard.MARGIN, com.newrearui.launcher.Panel.WIDTH - NoticeCard.MARGIN, NoticeShade.ROW_H)
                        else rect.set(left, 0f, com.newrearui.launcher.Panel.WIDTH.toFloat(), NoticeShade.ROW_H)
                        val rawStyle = l.style ?: com.newrearui.launcher.data.GlassStyle.DEFAULT
                        val bannerBlurPx = maxOf(rawStyle.blur + 8f, BANNER_MIN_GLASS_BLUR).coerceAtMost(64f)
                        val bannerStyle = if (bannerGlass) rawStyle.copy(blur = bannerBlurPx) else l.style
                        val c = runCatching { surface.lockHardwareCanvas() }.getOrNull() ?: surface.lockCanvas(null)
                        try {
                            c.drawColor(0, PorterDuff.Mode.CLEAR)
                            c.scale(rear.fitX, rear.fitY)
                            synchronized(ShellOverlay.DRAW) {
                                card.beginFrame(
                                    backdrop = frame?.sharp,
                                    luminance = frame?.luminance,
                                    meanLuminance = frame?.meanLuminance ?: 0.5f,
                                    scaleX = rear.fitX,
                                    scaleY = rear.fitY,
                                    style = bannerStyle,
                                    local = false,
                                )
                                card.draw(
                                    c, rect, shown(it), 1f, square = !rounded, screenTop = rect.top, look = l,
                                    from = was?.let(::shown), turn = turn,
                                )
                            }
                        } finally { surface.unlockCanvasAndPost(c) }
                        // Only reconfigure the compositor when switching to or from fallback blur.
                        if (it !== drawn || l !== drawnLook || (frame != null) != usingCapture) {
                            usingCapture = frame != null
                            SurfaceControl.Transaction().use { tx ->
                                val crop = android.graphics.Rect(
                                    Math.round(rect.left * rear.fitX), Math.round(rect.top * rear.fitY),
                                    Math.round(rect.right * rear.fitX), Math.round(rect.bottom * rear.fitY),
                                )
                                tx.setCrop(sc, crop).setCrop(blocker, crop)
                                val blur = if (bannerGlass && !usingCapture) {
                                    bannerStyle?.let { Math.round(it.blur.coerceIn(0f, 64f) * rear.fitX) } ?: BANNER_BLUR_PX
                                } else 0
                                val radius = NoticeCard.RADIUS * rear.fitX
                                val topRight = GlassCard.innerRadius(
                                    rear.cornerPx / rear.fitX, NoticeCard.MARGIN, NoticeCard.RADIUS,
                                ) * rear.fitX
                                if (!ShellOverlay.blurRegion(tx, sc, crop, blur, radius, topRight)) {
                                    ShellOverlay.roundCorners(tx, sc, if (blur > 0) radius else 0f)
                                    ShellOverlay.blurUnder(tx, sc, blur)
                                }
                                tx.apply()
                            }
                        }
                        drawn = it
                        drawnLook = l
                    }
                    // ITS TIME STARTS HERE, drawn and on a lit rear, not when it was asked for. The
                    // layer's making and the card's first drawing came out of the 260 ms it comes in
                    // over, and on a wake from dark the whole of that ran before the panel showed
                    // anything: it was simply there, or half way in (the owner, 2026-11-23). Not
                    // waited for past [LIT_WAIT_MS]: a rear that stays dark has nobody to wait for.
                    val waiting = synchronized(state) {
                        if (thread !== Thread.currentThread()) return
                        if (revision != handled) true
                        else if (!fresh) false
                        else if (!lit() && SystemClock.uptimeMillis() - madeAt < LIT_WAIT_MS) true
                        else { shownAt = SystemClock.uptimeMillis(); fresh = false; false }
                    }
                    if (waiting) { Thread.sleep(FRAME_MS); continue }
                    val now = SystemClock.uptimeMillis()
                    val (t, hold, fingerDown) = synchronized(state) {
                        Triple((if (dragging) touchStartedAt else now) - shownAt, holdMs, dragging)
                    }
                    val drag = dragFrame(now)
                    if (drag.finished) break
                    val gestureInProgress = fingerDown || drag.settling
                    if (!gestureInProgress && BannerTime.over(t, hold)) break
                    val shown = BannerTime.shown(t, hold)
                    val y = -(1f - shown) * BANNER_H + drag.y
                    val x = drag.x
                    val visibleTop = maxOf(0f, rect.top + y)
                    val visibleBottom = minOf(BANNER_H, rect.bottom + y)
                    val visibleLeft = maxOf(0f, rect.left + x)
                    val visibleRight = minOf(com.newrearui.launcher.Panel.WIDTH.toFloat(), rect.right + x)
                    synchronized(state) {
                        if (thread !== Thread.currentThread()) return
                        if (revision == handled) {
                            touchBounds = if (!exiting && shown > 0f && visibleBottom > visibleTop && visibleRight > visibleLeft) {
                                NoticeBannerTouch.Bounds(visibleLeft, visibleTop, visibleRight, visibleBottom)
                            } else null
                        }
                    }
                    if (x != placedX || y != placedY) {
                        SurfaceControl.Transaction().use { tx ->
                            tx.setPosition(sc, x * rear.fitX, y * rear.fitY)
                                .setPosition(blocker, x * rear.fitX, y * rear.fitY)
                                .apply()
                        }
                        placedX = x
                        placedY = y
                    }
                    val actualAlpha = shown * drag.alpha
                    if (alpha != actualAlpha) {
                        SurfaceControl.Transaction().use { tx ->
                            tx.setAlpha(sc, actualAlpha)
                                .setVisibility(sc, actualAlpha > 0f)
                                .setVisibility(blocker, actualAlpha > 0f)
                                .apply()
                        }
                        alpha = actualAlpha
                    }
                    // Held, it wakes for the frame it starts to leave on: asleep through that by up to
                    // IDLE_MS, it left with a jump.
                    val nap = if (was != null || shown < 1f || turning || drag.settling) FRAME_MS else BannerTime.idle(t, hold, IDLE_MS).coerceAtLeast(1L)
                    synchronized(state) {
                        if (thread === Thread.currentThread() && revision == handled) {
                            state.wait(if (dragging) FRAME_MS else nap)
                        }
                    }
                }
            } catch (_: InterruptedException) {
            } catch (e: Throwable) {
                Log.w(TAG, "notice banner stopped: ${e.message}")
            } finally {
                feed?.close()
                runCatching { surface?.release() }
                runCatching { blockerSurface?.release() }
                ShellLayer.remove(sc)
                ShellLayer.remove(blocker)
                synchronized(state) {
                    if (thread === Thread.currentThread()) {
                        thread = null
                        resetTouchLocked()
                        // A replacement may arrive after the last frame, while the old layers close.
                        if (item != null && revision != handled) {
                            startLocked()
                        } else {
                            item = null
                            before = null
                            exiting = false
                            settleExit = false
                        }
                    }
                }
            }
        }
    }

    companion object {
        /** A notification's headline while the back is locked. */
        private const val LOCKED_NOTICE = "New notification"
        private const val TAG = "NewRearUiRear"
        private const val SHUT_GRACE_MS = 32L
        private val BANNER_H = NoticeShade.ROW_H
        /** Minimum GlassPainter blur radius on incoming notification banners for heavy frost separation. */
        private const val BANNER_MIN_GLASS_BLUR = 24f
        /** The blur under the banner's card, SurfaceFlinger px: enough to quiet text behind it. */
        const val BANNER_BLUR_PX = 48
        /** The longest a banner waits for the rear to light before its time starts anyway. */
        private const val LIT_WAIT_MS = 1_500L
        private const val DRAG_SETTLE_MS = 160L
        private const val FRAME_MS = 16L
        private const val IDLE_MS = 100L

        private const val KEYS = "keys"
        private const val PKGS = "pkgs"
        private const val APPS = "apps"
        private const val TITLES = "titles"
        private const val TEXTS = "texts"
        private const val ICON = "icon:"

        /** The list for the binder, each app's icon once. */
        fun encode(items: List<NoticeShade.Item>, icons: Map<String, ByteArray>): Bundle = Bundle().apply {
            putStringArray(KEYS, items.map { it.key }.toTypedArray())
            putStringArray(PKGS, items.map { it.pkg }.toTypedArray())
            putStringArray(APPS, items.map { it.app }.toTypedArray())
            putStringArray(TITLES, items.map { it.title }.toTypedArray())
            putStringArray(TEXTS, items.map { it.text }.toTypedArray())
            for (pkg in items.map { it.pkg }.distinct()) icons[pkg]?.let { putByteArray(ICON + pkg, it) }
        }

        fun decode(b: Bundle?): List<NoticeShade.Item> {
            val keys = b?.getStringArray(KEYS) ?: return emptyList()
            val pkgs = b.getStringArray(PKGS) ?: return emptyList()
            val apps = b.getStringArray(APPS) ?: return emptyList()
            val titles = b.getStringArray(TITLES) ?: return emptyList()
            val texts = b.getStringArray(TEXTS) ?: return emptyList()
            return keys.indices.mapNotNull { i ->
                NoticeShade.Item(keys[i], pkgs.getOrNull(i) ?: return@mapNotNull null, apps.getOrNull(i).orEmpty(), titles.getOrNull(i).orEmpty(), texts.getOrNull(i).orEmpty())
            }
        }
    }
}
