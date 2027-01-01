package com.newrearui.launcher.rear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.SurfaceControl

/**
 * Unified 120Hz VSync 2D HyperOS-style app open & close morph engine on [ShellLayer.Z_CLOSE_ICON]
 * (plus a pure-black whole-screen backing on [ShellLayer.Z_CLOSE_BG] for confined apps so the
 * ENTIRE rear display — camera wing + app content — closes as one unified rounded card).
 *
 * Uses three independent 2nd-order [PhysicsSpring]s (`cxSpring`, `cySpring`, `fSpring`):
 * - **Open (`begin`, `beginLiveOpen`)**: Starts immediately at T=0 across the whole rear screen
 *   (`0..widthPx x 0..heightPx`) with corners smoothly expanding to `rear.cornerPx` (zero snap)
 *   while progressively blurring the background drawer (`0 -> 1`).
 * - **Close (`beginClose` / `updateCloseFinger` / `finishClose` / `cancelClose`)**: Tracks your
 *   finger in 2D with lively side-to-side motion and soft vertical lift while progressively
 *   unblurring the background drawer (`1 -> 0`). Normal closes glide cleanly with zero upward
 *   jump; hard upward flings (`>= UP_FLING_JUMP_THRESHOLD`) loft playfully before curving in.
 *   On landing, reveals the resting drawer icon (`onBeforeHide`) and waits for SurfaceFlinger
 *   to latch it BEFORE hiding [ShellLayer.Z_CLOSE_ICON] so the icon never flickers.
 */
internal class IconOpenOverlay(
    private val layerStack: Int,
    private val rear: RearGeometry,
) {
    private enum class Mode {
        OPEN_CARD,
        OPEN_LIVE,
        INTERRUPT_DRAG,
        CLOSE_DRAG,
        CLOSE_COMMIT,
        CLOSE_CANCEL,
    }

    private class SwitchRequest(
        val token: Int,
        val from: RectF,
        val icon: Bitmap?,
        val bgColor: Int,
        val appIndex: Int,
        val atMs: Long,
    )

    private class RetractingCard(
        val appIndex: Int,
        val from: RectF,
        val icon: Bitmap?,
        val bgColor: Int,
        val startMs: Long,
        val fSpring: PhysicsSpring,
        val cxSpring: PhysicsSpring,
        val cySpring: PhysicsSpring,
        var curF: Float,
    )

    private val lock = Any()
    private var threadGen = 0
    private var gen = 0
    private var active = false
    private var activeAppIndex = -1
    private var mode = Mode.OPEN_CARD
    private var expanded = false
    private var revealLocked = false
    private var openInterrupted = false
    private var interruptOriginF = 0f
    private var interruptOriginCx = 0f
    private var interruptOriginCy = 0f
    private var interruptAtMs = 0L
    private var revealAt = 0L
    private var cancelAt = 0L
    private var pendingSwitch: SwitchRequest? = null
    private var onHiddenApps: ((Set<Int>) -> Unit)? = null

    // Live 2D drag targets & state (in rear pixels and morph fraction 0..1).
    private var dragTargetF = 0f
    private var dragTargetCx = 0f
    private var dragTargetCy = 0f
    private var dragUpdatedAt = 0L

    private var currentF = 0f
    private var currentCx = 0f
    private var currentCy = 0f
    private var currentFromCx = Float.NaN
    private var currentFromCy = Float.NaN

    // Fling release velocities passed on finger lift.
    private var pendingVelF = 0f
    private var pendingVelX = 0f
    private var pendingVelY = 0f
    private var springArmed = false

    private var livePd: PrivateDisplay? = null
    @Volatile private var closeSnapshotBmp: Bitmap? = null
    private var onFirstFrame: (() -> Unit)? = null
    private var isDrawerReady: (() -> Boolean)? = null
    private var onBeforeHide: (() -> Unit)? = null
    private var onComplete: (() -> Unit)? = null
    private val deferredCleanups = ArrayList<() -> Unit>()
    private var onBackdropBlur: ((Float) -> Unit)? = null
    private var thread: Thread? = null
    private var layer: SurfaceControl? = null
    private var bgLayer: SurfaceControl? = null
    private var cardContainer: SurfaceControl? = null

    /** Starts an instant T=0 HyperOS spring open (`f: 1 -> 0`) from [iconRectPx] across the whole rear screen. */
    fun begin(
        iconRectPx: RectF,
        targetArea: GuestShape.Bounds,
        icon: Bitmap?,
        appIndex: Int = -1,
        onBlur: ((Float) -> Unit)? = null,
        onFirstFramePosted: (() -> Unit)? = null,
        onHiddenAppsChanged: ((Set<Int>) -> Unit)? = null,
    ): Int {
        // If this exact icon is still flying back from a close, catch it right in mid-air
        // at its exact current (f, cx, cy) instead of snapping back to the resting slot!
        var catchF = 1f
        var catchCx = iconRectPx.centerX()
        var catchCy = iconRectPx.centerY()
        synchronized(lock) {
            if (active && (mode == Mode.CLOSE_COMMIT || mode == Mode.INTERRUPT_DRAG || mode == Mode.CLOSE_DRAG) &&
                !currentFromCx.isNaN() &&
                kotlin.math.abs(currentFromCx - catchCx) <= 12f &&
                kotlin.math.abs(currentFromCy - catchCy) <= 12f
            ) {
                catchF = currentF.coerceIn(0.05f, 1f)
                catchCx = currentCx
                catchCy = currentCy
            }
        }
        return startSession(
            initialMode = Mode.OPEN_CARD,
            initialF = catchF,
            initialCx = catchCx,
            initialCy = catchCy,
            iconRectPx = iconRectPx,
            targetArea = targetArea,
            icon = icon,
            appIndex = appIndex,
            pd = null,
            withWholeBg = false,
            onDone = null,
            onBlur = onBlur,
            onFirst = onFirstFramePosted,
            onHidden = onHiddenAppsChanged,
            drawerReady = null,
        )
    }

    /** True while any close/interrupt-close morph is active (blocks Vivo multi-tap switching to OTHER apps during close). */
    fun isClosingActive(): Boolean = synchronized(lock) {
        active && (mode == Mode.CLOSE_DRAG || mode == Mode.CLOSE_COMMIT || mode == Mode.INTERRUPT_DRAG || mode == Mode.CLOSE_CANCEL)
    }

    /** App index currently closing back into its drawer slot, or `-1` when none / unknown. */
    fun closingAppIndex(): Int = synchronized(lock) {
        if (active && (mode == Mode.CLOSE_COMMIT || mode == Mode.INTERRUPT_DRAG || mode == Mode.CLOSE_DRAG)) activeAppIndex else -1
    }

    /**
     * True while an opening card is still early enough in its expansion (`f >= MULTI_TAP_MIN_F`)
     * that tapping another app icon (Vivo OriginOS multitouch style) can smoothly retract the
     * current card and launch the newly tapped app instead. Once it gets too far (`f < MULTI_TAP_MIN_F`),
     * returns false so the user has to swipe up normally to close.
     */
    fun canMultiTapSwitch(): Boolean = synchronized(lock) {
        active && mode == Mode.OPEN_CARD && !revealLocked && revealAt == 0L && cancelAt == 0L &&
            !openInterrupted && currentF >= MULTI_TAP_MIN_F
    }

    /**
     * Vivo OriginOS-style rapid/multitouch app switch: while the current opening card is still early
     * (`f >= MULTI_TAP_MIN_F`), seamlessly retracts the old card back into its own icon slot AND
     * launches the new tapped app on the exact same 120Hz surface with zero SurfaceControl churn.
     * Returns the new open token, or `-1` if too far into opening / closing / same icon.
     */
    fun switchOpenTarget(
        iconRectPx: RectF,
        icon: Bitmap?,
        newAppIndex: Int,
        onHiddenAppsChanged: ((Set<Int>) -> Unit)? = null,
    ): Int {
        val bg = sampleEdgeBg(icon)
        synchronized(lock) {
            if (!active || mode != Mode.OPEN_CARD || revealLocked || revealAt != 0L || cancelAt != 0L || openInterrupted) {
                return -1
            }
            if (currentF < MULTI_TAP_MIN_F) return -1
            if (newAppIndex >= 0 && newAppIndex == activeAppIndex) return -1
            val newToken = ++gen
            activeAppIndex = newAppIndex
            expanded = false
            revealLocked = false
            openInterrupted = false
            revealAt = 0L
            cancelAt = 0L
            if (onHiddenAppsChanged != null) onHiddenApps = onHiddenAppsChanged
            pendingSwitch = SwitchRequest(
                token = newToken,
                from = RectF(iconRectPx),
                icon = icon,
                bgColor = bg,
                appIndex = newAppIndex,
                atMs = SystemClock.uptimeMillis(),
            )
            // Reflect the newly tapped card's starting fraction right away so a 3rd simultaneous finger sees f ~ 1.0!
            currentF = 1f
            currentCx = iconRectPx.centerX()
            currentCy = iconRectPx.centerY()
            currentFromCx = iconRectPx.centerX()
            currentFromCy = iconRectPx.centerY()
            (lock as Object).notifyAll()
            return newToken
        }
    }

    /** Starts an instant T=0 live HyperOS spring open (`f: 1 -> 0`) for an already-drawn [pd] (Resume). */
    fun beginLiveOpen(
        iconRectPx: RectF,
        pd: PrivateDisplay,
        icon: Bitmap?,
        onBlur: ((Float) -> Unit)? = null,
        onFirstFramePosted: (() -> Unit)? = null,
        onDone: () -> Unit,
    ): Int = startSession(
        initialMode = Mode.OPEN_LIVE,
        initialF = 1f,
        initialCx = iconRectPx.centerX(),
        initialCy = iconRectPx.centerY(),
        iconRectPx = iconRectPx,
        targetArea = pd.fullRear,
        icon = icon,
        appIndex = -1,
        pd = pd,
        withWholeBg = pd.area.left > 0,
        onDone = onDone,
        onBlur = onBlur,
        onFirst = onFirstFramePosted,
        onHidden = null,
        drawerReady = null,
    )

    /** Begins a 2D finger-tracked whole-screen HyperOS close (`f: 0 -> 1`) driving [Z_CLOSE_BG], [pd], and [Z_CLOSE_ICON]. */
    fun beginClose(
        iconRectPx: RectF,
        pd: PrivateDisplay,
        icon: Bitmap?,
        onBlur: ((Float) -> Unit)? = null,
        onBgReady: (() -> Unit)? = null,
        drawerReady: (() -> Boolean)? = null,
    ): Int = startSession(
        initialMode = Mode.CLOSE_DRAG,
        initialF = 0f,
        initialCx = pd.fullRear.left + pd.fullRear.width * 0.5f,
        initialCy = pd.fullRear.top + pd.fullRear.height * 0.5f,
        iconRectPx = iconRectPx,
        targetArea = pd.fullRear,
        icon = icon,
        appIndex = -1,
        pd = pd,
        withWholeBg = pd.area.left > 0,
        onDone = null,
        onBlur = onBlur,
        onFirst = onBgReady,
        onHidden = null,
        drawerReady = drawerReady,
    )

    /**
     * Begins an immediate HyperOS close animation from a captured full-app [snapshot] bitmap
     * (used when root Back finishes/hides a guest whose live surface may already be gone).
     */
    fun beginBitmapClose(
        iconRectPx: RectF,
        targetArea: GuestShape.Bounds,
        withWholeBg: Boolean,
        snapshot: Bitmap?,
        icon: Bitmap?,
        onBlur: ((Float) -> Unit)? = null,
        onFirstFramePosted: (() -> Unit)? = null,
        drawerReady: (() -> Boolean)? = null,
        onLandedBeforeHide: (() -> Unit)? = null,
        onDone: () -> Unit,
    ): Int {
        closeSnapshotBmp = snapshot
        val token = startSession(
            initialMode = Mode.CLOSE_COMMIT,
            initialF = 0f,
            initialCx = targetArea.left + targetArea.width * 0.5f,
            initialCy = targetArea.top + targetArea.height * 0.5f,
            iconRectPx = iconRectPx,
            targetArea = targetArea,
            icon = icon,
            appIndex = -1,
            pd = null,
            withWholeBg = withWholeBg,
            onDone = onDone,
            onBlur = onBlur,
            onFirst = onFirstFramePosted,
            onHidden = null,
            drawerReady = drawerReady,
        )
        synchronized(lock) {
            if (gen == token && active && mode == Mode.CLOSE_COMMIT) {
                onBeforeHide = onLandedBeforeHide
            }
        }
        return token
    }

    /**
     * Live 2D finger movement during close: [dxPx] (right positive) and [dyUpPx] (up positive)
     * in rear display pixels from touch-down. Moves the whole screen freely side-to-side with
     * gentle vertical lift (preventing accidental upward jumping) and rubber-band scale.
     */
    fun updateCloseFinger(token: Int, dxPx: Float, dyUpPx: Float, atMs: Long) {
        synchronized(lock) {
            if (gen != token || !active || mode != Mode.CLOSE_DRAG) return
            val pd = livePd ?: return
            val full = pd.fullRear
            val areaCx = full.left + full.width * 0.5f
            val areaCy = full.top + full.height * 0.5f
            val upNorm = (dyUpPx / (rear.heightPx * 0.52f)).coerceAtLeast(0f)
            val sideNorm = kotlin.math.abs(dxPx) / (rear.widthPx * 1.1f)
            val combined = upNorm + sideNorm * 0.25f
            dragTargetF = ((1f - kotlin.math.exp(-combined * 1.18f)) * 0.70f).coerceIn(0f, 0.76f)
            // Lively side-to-side tracking + gentle vertical lift with soft ceiling so normal swipes stay grounded.
            dragTargetCx = areaCx + dxPx * 0.90f
            val liftedY = if (dyUpPx >= 0f) {
                (rear.heightPx * 0.26f) * kotlin.math.tanh((dyUpPx / (rear.heightPx * 0.55f)).toDouble()).toFloat()
            } else {
                dyUpPx * 0.16f
            }
            dragTargetCy = areaCy - liftedY
            dragUpdatedAt = atMs
            (lock as Object).notifyAll()
        }
    }

    /**
     * Commits the close gesture onto the 2D HyperOS springs (`(cx, cy, f) -> (iconCx, iconCy, 1)`).
     * [onLandedBeforeHide] runs on the exact landed frame BEFORE [ShellLayer.Z_CLOSE_ICON] hides
     * so the resting drawer icon latches underneath with zero flicker; [onDone] runs right after.
     */
    fun finishClose(
        token: Int,
        velXPxPerSec: Float,
        velYPxPerSec: Float,
        velFPerSec: Float,
        onLandedBeforeHide: (() -> Unit)? = null,
        onDone: () -> Unit,
    ): Boolean {
        synchronized(lock) {
            if (gen != token || !active || mode != Mode.CLOSE_DRAG) return false
            mode = Mode.CLOSE_COMMIT
            pendingVelX = velXPxPerSec.coerceIn(-MAX_FLING_PX_S, MAX_FLING_PX_S)
            pendingVelY = velYPxPerSec.coerceIn(-MAX_FLING_PX_S, MAX_FLING_PX_S)
            pendingVelF = velFPerSec.coerceIn(0f, 14f)
            springArmed = false
            onBeforeHide = onLandedBeforeHide
            onComplete = onDone
            (lock as Object).notifyAll()
            return true
        }
    }

    /** Cancels the close gesture, springing back to full screen (`(cx, cy, f) -> (areaCx, areaCy, 0)`). */
    fun cancelClose(
        token: Int,
        velXPxPerSec: Float,
        velYPxPerSec: Float,
        velFPerSec: Float,
        onDone: () -> Unit,
    ): Boolean {
        synchronized(lock) {
            if (gen != token || !active || mode != Mode.CLOSE_DRAG) return false
            mode = Mode.CLOSE_CANCEL
            pendingVelX = velXPxPerSec.coerceIn(-MAX_FLING_PX_S, MAX_FLING_PX_S)
            pendingVelY = velYPxPerSec.coerceIn(-MAX_FLING_PX_S, MAX_FLING_PX_S)
            pendingVelF = velFPerSec.coerceIn(-14f, 0f)
            springArmed = false
            onBeforeHide = null
            onComplete = onDone
            (lock as Object).notifyAll()
            return true
        }
    }

    /**
     * If a launching full-screen app finishes drawing while the open spring is still mid-flight (`f > 0.14`),
     * seamlessly attach [pd] onto [ShellLayer.Z_CLOSE] so the real app crossfades out of its icon live.
     */
    fun attachLive(token: Int, pd: PrivateDisplay, iconRectPx: RectF): Boolean {
        val fNow: Float
        val cxNow: Float
        val cyNow: Float
        synchronized(lock) {
            if (gen != token || !active || mode != Mode.OPEN_CARD) return false
            fNow = currentF
            cxNow = currentCx
            cyNow = currentCy
            if (fNow <= 0.14f) return false
        }
        if (!pd.handoffLiveOpen(iconRectPx, fNow, cxNow, cyNow)) return false
        val accepted = synchronized(lock) {
            if (gen != token || !active || mode != Mode.OPEN_CARD) {
                false
            } else {
                livePd = pd
                mode = Mode.OPEN_LIVE
                (lock as Object).notifyAll()
                true
            }
        }
        if (!accepted) {
            pd.show(false)
            pd.resetClose(restore = true)
        }
        return accepted
    }

    /**
     * Grabs an in-flight app open (`OPEN_CARD` or `OPEN_LIVE`, including while holding for a slow cold-start)
     * right at its exact current `(f, cx, cy)` and hands live 2D control to the user's finger so the app
     * can be closed mid-open just like HyperOS. Returns false if the open has already started revealing.
     */
    fun grabOpenToClose(token: Int, atMs: Long): Boolean {
        synchronized(lock) {
            if (gen != token || !active || revealLocked || revealAt != 0L || cancelAt != 0L) return false
            if (mode != Mode.OPEN_CARD && mode != Mode.OPEN_LIVE) return false
            interruptOriginF = currentF.coerceIn(0f, 0.94f)
            interruptOriginCx = currentCx
            interruptOriginCy = currentCy
            dragTargetF = interruptOriginF
            dragTargetCx = interruptOriginCx
            dragTargetCy = interruptOriginCy
            dragUpdatedAt = atMs
            interruptAtMs = atMs
            expanded = false
            openInterrupted = false
            mode = Mode.INTERRUPT_DRAG
            (lock as Object).notifyAll()
            return true
        }
    }

    /** Live 2D finger drag after grabbing an opening card mid-flight via [grabOpenToClose]. */
    fun updateInterruptFinger(token: Int, dxPx: Float, dyUpPx: Float, atMs: Long) {
        synchronized(lock) {
            if (gen != token || !active || mode != Mode.INTERRUPT_DRAG) return
            val upNorm = (dyUpPx / (rear.heightPx * 0.46f)).coerceAtLeast(0f)
            val sideNorm = kotlin.math.abs(dxPx) / (rear.widthPx * 1.1f)
            val combined = upNorm + sideNorm * 0.25f
            val headroom = (0.86f - interruptOriginF).coerceAtLeast(0.16f)
            val extraF = (1f - kotlin.math.exp(-combined * 1.25f)) * headroom
            dragTargetF = (interruptOriginF + extraF).coerceIn(0f, 0.88f)
            dragTargetCx = interruptOriginCx + dxPx * 0.90f
            val liftedY = if (dyUpPx >= 0f) {
                (rear.heightPx * 0.26f) * kotlin.math.tanh((dyUpPx / (rear.heightPx * 0.55f)).toDouble()).toFloat()
            } else {
                dyUpPx * 0.16f
            }
            dragTargetCy = interruptOriginCy - liftedY
            dragUpdatedAt = atMs
            (lock as Object).notifyAll()
        }
    }

    /**
     * Commits closing a mid-open interrupted card back into its resting drawer icon.
     * Immediately marks the open as interrupted so [awaitExpanded] returns `false` and the
     * background launch aborts cleanly without popping up over the drawer.
     */
    fun finishInterruptClose(
        token: Int,
        velXPxPerSec: Float,
        velYPxPerSec: Float,
        velFPerSec: Float,
        onLandedBeforeHide: (() -> Unit)? = null,
        onDone: () -> Unit,
    ): Boolean {
        synchronized(lock) {
            if (gen != token || !active || mode != Mode.INTERRUPT_DRAG) return false
            openInterrupted = true
            mode = Mode.CLOSE_COMMIT
            pendingVelX = velXPxPerSec.coerceIn(-MAX_FLING_PX_S, MAX_FLING_PX_S)
            pendingVelY = velYPxPerSec.coerceIn(-MAX_FLING_PX_S, MAX_FLING_PX_S)
            pendingVelF = velFPerSec.coerceIn(0f, 14f)
            springArmed = false
            onBeforeHide = onLandedBeforeHide
            onComplete = onDone
            (lock as Object).notifyAll()
            return true
        }
    }

    /** User pulled back down after grabbing a mid-open card: smoothly spring back to completing the open. */
    fun cancelInterruptToOpen(
        token: Int,
        velXPxPerSec: Float,
        velYPxPerSec: Float,
        velFPerSec: Float,
    ): Boolean {
        synchronized(lock) {
            if (gen != token || !active || mode != Mode.INTERRUPT_DRAG) return false
            openInterrupted = false
            mode = if (livePd != null) Mode.OPEN_LIVE else Mode.OPEN_CARD
            pendingVelX = velXPxPerSec.coerceIn(-MAX_FLING_PX_S, MAX_FLING_PX_S)
            pendingVelY = velYPxPerSec.coerceIn(-MAX_FLING_PX_S, MAX_FLING_PX_S)
            pendingVelF = velFPerSec.coerceIn(-14f, 0f)
            springArmed = false
            (lock as Object).notifyAll()
            return true
        }
    }

    /** True once the user committed closing this opening session mid-flight. */
    fun isOpenInterrupted(token: Int): Boolean = synchronized(lock) {
        gen == token && openInterrupted
    }

    /**
     * Schedules heavy display/task cleanup (e.g. `VirtualDisplay.release()` / `dropGuest`) to run
     * AFTER the closing animation finishes and hides its layers, preventing SurfaceFlinger stalls
     * mid-glide. If this session is already finished or superseded, runs immediately off-thread.
     */
    fun runAfterClose(token: Int, action: () -> Unit) {
        val runNow: Boolean
        synchronized(lock) {
            if (gen == token && active && (mode == Mode.CLOSE_COMMIT || mode == Mode.INTERRUPT_DRAG || mode == Mode.CLOSE_DRAG)) {
                deferredCleanups.add(action)
                runNow = false
            } else {
                runNow = true
            }
        }
        if (runNow) {
            Thread({ runCatching { action() } }, "portal-morph-cleanup").apply { isDaemon = true; start() }
        }
    }

    /**
     * Atomically locks the open session for reveal (called under `sheetLock` right before `sheetDown`).
     * Returns `false` if the user is currently grabbing or has already interrupted/closed this open.
     */
    fun tryBeginReveal(token: Int): Boolean = synchronized(lock) {
        if (gen != token || !active || openInterrupted || cancelAt != 0L) return false
        if (mode != Mode.OPEN_CARD && mode != Mode.OPEN_LIVE) return false
        revealLocked = true
        true
    }

    /**
     * Waits until the open spring reaches full screen (returns `true`), or returns `false` if the
     * user interrupted and closed it mid-open (or it was cancelled). While the user is actively
     * dragging an interrupted open, keeps waiting until they either commit close or cancel back to open.
     */
    fun awaitExpanded(token: Int): Boolean {
        var until = SystemClock.uptimeMillis() + OPEN_WAIT_MAX_MS
        synchronized(lock) {
            while (gen == token && active && !openInterrupted && cancelAt == 0L) {
                if (expanded && mode != Mode.INTERRUPT_DRAG) return true
                val left = if (mode == Mode.INTERRUPT_DRAG) {
                    until = SystemClock.uptimeMillis() + OPEN_WAIT_MAX_MS
                    250L
                } else {
                    until - SystemClock.uptimeMillis()
                }
                if (left <= 0L) break
                runCatching { (lock as Object).wait(left) }
            }
            return gen == token && !openInterrupted && cancelAt == 0L && (expanded || mode == Mode.OPEN_CARD || mode == Mode.OPEN_LIVE)
        }
    }

    /** The live app and strip are ready underneath and the drawer has hidden: reveal cleanly. */
    fun reveal(token: Int) {
        synchronized(lock) {
            if (gen != token || !active) return
            if (revealAt == 0L) revealAt = SystemClock.uptimeMillis()
            (lock as Object).notifyAll()
        }
    }

    /** Cancel any active morph cleanly (e.g. launch failed or screen went dark). */
    fun cancel(token: Int = -1) {
        synchronized(lock) {
            if (token >= 0 && gen != token) return
            if (!active) return
            if (cancelAt == 0L) cancelAt = SystemClock.uptimeMillis()
            onBeforeHide = null
            onComplete = null
            (lock as Object).notifyAll()
        }
    }

    private fun startSession(
        initialMode: Mode,
        initialF: Float,
        initialCx: Float,
        initialCy: Float,
        iconRectPx: RectF,
        targetArea: GuestShape.Bounds,
        icon: Bitmap?,
        appIndex: Int,
        pd: PrivateDisplay?,
        withWholeBg: Boolean,
        onDone: (() -> Unit)?,
        onBlur: ((Float) -> Unit)?,
        onFirst: (() -> Unit)?,
        onHidden: ((Set<Int>) -> Unit)?,
        drawerReady: (() -> Boolean)?,
    ): Int {
        val bg = sampleEdgeBg(icon)
        val myThreadGen: Int
        val myGen: Int
        val prevThread: Thread?
        val prevLayer: SurfaceControl?
        val prevBgLayer: SurfaceControl?
        val prevContainer: SurfaceControl?
        val prevPd: PrivateDisplay?
        val prevCleanups: List<() -> Unit>
        synchronized(lock) {
            myThreadGen = ++threadGen
            myGen = ++gen
            active = true
            activeAppIndex = appIndex
            mode = initialMode
            expanded = false
            revealLocked = false
            openInterrupted = false
            interruptOriginF = initialF
            interruptOriginCx = initialCx
            interruptOriginCy = initialCy
            interruptAtMs = 0L
            revealAt = 0L
            cancelAt = 0L
            pendingSwitch = null
            dragTargetF = initialF
            dragTargetCx = initialCx
            dragTargetCy = initialCy
            dragUpdatedAt = SystemClock.uptimeMillis()
            currentF = initialF
            currentCx = initialCx
            currentCy = initialCy
            currentFromCx = iconRectPx.centerX()
            currentFromCy = iconRectPx.centerY()
            pendingVelF = 0f
            pendingVelX = 0f
            pendingVelY = 0f
            springArmed = false
            prevPd = livePd
            livePd = pd
            onFirstFrame = onFirst
            onHiddenApps = onHidden
            isDrawerReady = drawerReady
            onBeforeHide = null
            onComplete = onDone
            prevCleanups = if (deferredCleanups.isNotEmpty()) deferredCleanups.toList().also { deferredCleanups.clear() } else emptyList()
            onBackdropBlur = onBlur
            prevThread = thread
            prevLayer = layer
            prevBgLayer = bgLayer
            prevContainer = cardContainer
            thread = null
            layer = null
            bgLayer = null
            cardContainer = null
            (lock as Object).notifyAll()
        }
        prevThread?.interrupt()
        if (prevCleanups.isNotEmpty()) {
            Thread({ prevCleanups.forEach { runCatching { it() } } }, "portal-morph-cleanup").apply { isDaemon = true; start() }
        }
        prevPd?.detachMorphContainer(hideLayer = false, keepOnCloseLayer = true, expectedContainer = prevContainer)
        if (prevLayer != null || prevBgLayer != null || prevContainer != null) {
            runCatching {
                SurfaceControl.Transaction().use { tx ->
                    prevLayer?.let { tx.setVisibility(it, false) }
                    prevBgLayer?.let { tx.setVisibility(it, false) }
                    prevContainer?.let { tx.setVisibility(it, false) }
                    tx.apply()
                }
            }
        }
        val from = RectF(iconRectPx)
        val t = Thread({ run(myThreadGen, myGen, from, targetArea, icon, bg, appIndex, withWholeBg) }, "portal-icon-morph").apply { isDaemon = true }
        synchronized(lock) {
            if (threadGen == myThreadGen) thread = t
        }
        t.start()
        return myGen
    }

    private fun run(
        myThreadGen: Int,
        initialToken: Int,
        from: RectF,
        targetArea: GuestShape.Bounds,
        icon: Bitmap?,
        bgColor: Int,
        initialAppIndex: Int,
        withWholeBg: Boolean,
    ) {
        var sc: SurfaceControl? = null
        var surface: Surface? = null
        var containerSc: SurfaceControl? = null
        var bgSc: SurfaceControl? = null
        var bgSurface: Surface? = null
        var attachedPd: PrivateDisplay? = null
        var finalMode = Mode.OPEN_CARD
        var completionToRun: (() -> Unit)? = null
        val snapBmp = closeSnapshotBmp
        if (snapBmp != null) closeSnapshotBmp = null
        val snapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val snapRect = RectF()
        val cutoutFraction = if (withWholeBg && targetArea.width > 0) {
            rear.cutoutPx.toFloat() / targetArea.width.toFloat()
        } else 0f
        try {
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY) }
            val created = ShellLayer.create(
                "portal-icon-morph",
                layerStack,
                ShellLayer.Z_CLOSE_ICON,
                rear.widthPx,
                rear.heightPx,
                trusted = true,
                visible = true,
                format = PixelFormat.TRANSLUCENT,
            )
            sc = created
            val initPd = synchronized(lock) { if (threadGen == myThreadGen) livePd else null }
            val createdContainer = if (withWholeBg && initPd != null) {
                runCatching {
                    ShellLayer.createContainer(
                        "portal-icon-morph-card",
                        layerStack,
                        ShellLayer.Z_CLOSE,
                        trusted = false,
                        visible = true,
                    )
                }.getOrNull()
            } else null
            containerSc = createdContainer
            val createdBg = if (withWholeBg && createdContainer != null) {
                runCatching {
                    ShellLayer.create(
                        "portal-icon-morph-bg",
                        layerStack,
                        0,
                        rear.widthPx,
                        rear.heightPx,
                        trusted = true,
                        visible = true,
                        format = PixelFormat.OPAQUE,
                        opaque = true,
                        parent = createdContainer,
                    )
                }.getOrNull()
            } else null
            bgSc = createdBg
            synchronized(lock) {
                if (threadGen != myThreadGen) return
                layer = created
                bgLayer = createdBg
                cardContainer = createdContainer
            }
            val s = Surface(created)
            surface = s
            val bgs = createdBg?.let { Surface(it) }
            bgSurface = bgs
            // Paint the pure-black camera-wing backing ONCE, then attach both `bgSc` (0..width at Z=0)
            // and `pd.layer` (area.left..area.right at Z=1) under `cardContainer` so SurfaceFlinger clips them
            // to ONE unified outer rounded rect with zero curved notch and zero transparent side bars!
            if (bgs != null) {
                runCatching {
                    val c = bgs.lockCanvas(null)
                    try { c.drawColor(Color.BLACK) } finally { bgs.unlockCanvasAndPost(c) }
                }
            }
            if (synchronized(lock) { threadGen != myThreadGen }) return
            if (createdContainer != null && initPd != null && initPd.attachMorphContainer(createdContainer, createdBg)) {
                attachedPd = initPd
            }
            runCatching {
                s.setFrameRate(120f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT, Surface.CHANGE_FRAME_RATE_ALWAYS)
            }

            val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val clipPath = Path()
            val radii = FloatArray(8)
            val box = RectF()
            val iconBox = RectF()
            val rBox = RectF()
            val rRadii = FloatArray(8)
            val rClipPath = Path()
            var startMs = SystemClock.uptimeMillis()
            val screenCornerPx = rear.cornerPx.toFloat()

            val areaCx = targetArea.left + targetArea.width * 0.5f
            val areaCy = targetArea.top + targetArea.height * 0.5f
            // Confined apps live in [cutoutPx..widthPx], so their visual center is at usableRatioX (~0.652)
            // inside the whole-screen card [0..widthPx]. Both open AND close use this exact same center!
            val isConfined = if (initPd != null) initPd.area.left > 0 else rear.cutoutPx > 0
            val usableRatioX = if (isConfined) {
                (rear.cutoutPx + rear.widthPx) * 0.5f / rear.widthPx.toFloat()
            } else {
                0.5f
            }
            var curFrom = from
            var curIcon = icon
            var curBgColor = bgColor
            var curAppIdx = initialAppIndex
            var curToken = initialToken
            var iconBaseSide = minOf(curFrom.width(), curFrom.height())
            var iconCx = curFrom.centerX()
            var iconCy = curFrom.centerY()
            val retracting = ArrayList<RetractingCard>()
            var activeF = 1f
            var activeCx = iconCx
            var activeCy = iconCy
            var pendingHiddenNotify: Set<Int>? = null

            val fSpring = PhysicsSpring(
                stiffness = IconMorph.SPRING_STIFFNESS,
                dampingRatio = IconMorph.SPRING_DAMPING,
                restEpsilon = 0.0012f,
            )
            val cxSpring = PhysicsSpring(
                stiffness = IconMorph.POS_STIFFNESS,
                dampingRatio = IconMorph.POS_DAMPING,
                restEpsilon = 0.4f,
            )
            val cySpring = PhysicsSpring(
                stiffness = IconMorph.VERT_NORMAL_STIFFNESS,
                dampingRatio = IconMorph.VERT_NORMAL_DAMPING,
                restEpsilon = 0.4f,
            )

            var hardware = true
            var firstFrameSent = false
            var lastDrawnF = -1f
            var lastDrawnCx = Float.NaN
            var lastDrawnCy = Float.NaN
            var lastDrawnAlpha = -1f
            var lastMode: Mode? = null
            var lastStepMs = startMs
            var commitStartMs = 0L

            var smoothedF = 0f
            var smoothedCx = areaCx
            var smoothedCy = areaCy
            var smoothedVelF = 0f
            var smoothedVelX = 0f
            var smoothedVelY = 0f

            while (!Thread.currentThread().isInterrupted) {
                val now = SystemClock.uptimeMillis()
                val dtSec = ((now - lastStepMs).coerceIn(1L, 64L)) / 1000f
                lastStepMs = now

                val curMode: Mode
                val curPd: PrivateDisplay?
                val blurCb: ((Float) -> Unit)?
                val hiddenCb: ((Set<Int>) -> Unit)?
                val readyFn: (() -> Boolean)?
                val revAt: Long
                val canAt: Long
                val intAtMs: Long
                val targetDragF: Float
                val targetDragCx: Float
                val targetDragCy: Float
                val lastDragMs: Long
                val needArm: Boolean
                val armVelF: Float
                val armVelX: Float
                val armVelY: Float
                val switchReq: SwitchRequest?
                val hasCompletion: Boolean
                val stale: Boolean
                synchronized(lock) {
                    stale = threadGen != myThreadGen
                    curMode = mode
                    curPd = livePd
                    blurCb = onBackdropBlur
                    hiddenCb = onHiddenApps
                    readyFn = isDrawerReady
                    revAt = revealAt
                    canAt = cancelAt
                    intAtMs = interruptAtMs
                    targetDragF = dragTargetF
                    targetDragCx = dragTargetCx
                    targetDragCy = dragTargetCy
                    lastDragMs = dragUpdatedAt
                    needArm = !springArmed
                    armVelF = pendingVelF
                    armVelX = pendingVelX
                    armVelY = pendingVelY
                    switchReq = pendingSwitch
                    hasCompletion = onComplete != null
                    if (switchReq != null) pendingSwitch = null
                    if (needArm && curMode != Mode.CLOSE_DRAG && curMode != Mode.INTERRUPT_DRAG) springArmed = true
                }
                if (stale) break

                // Process Vivo OriginOS rapid/multitouch switch seamlessly in-place on this exact 120Hz surface!
                if (switchReq != null) {
                    // Move old active card into `retracting` right at its live (activeF, activeCx, activeCy) -> springs back to its icon!
                    val oldStartF = activeF.coerceIn(0.02f, 0.98f)
                    val oldDist = (1f - oldStartF).coerceAtLeast(0.01f)
                    val rf = PhysicsSpring(IconMorph.CLOSE_SCALE_STIFFNESS, IconMorph.CLOSE_SCALE_DAMPING, 0.0012f)
                    val rx = PhysicsSpring(IconMorph.POS_STIFFNESS, IconMorph.POS_DAMPING, 0.4f)
                    val ry = PhysicsSpring(IconMorph.VERT_NORMAL_STIFFNESS, IconMorph.VERT_NORMAL_DAMPING, 0.4f)
                    rf.snap(oldStartF, now)
                    rf.retarget(1f, now, addVelocity = IconMorph.CLOSE_MIN_VELOCITY * oldDist)
                    rx.snap(activeCx, now)
                    rx.retarget(iconCx, now)
                    ry.snap(activeCy, now)
                    ry.retarget(iconCy, now)
                    retracting.removeAll { it.appIndex >= 0 && it.appIndex == curAppIdx }
                    retracting.add(RetractingCard(curAppIdx, RectF(curFrom), curIcon, curBgColor, now, rf, rx, ry, oldStartF))

                    // If the newly tapped app was already retracting, catch it right in mid-air with zero snap!
                    var newStartF = 1f
                    var newStartCx = switchReq.from.centerX()
                    var newStartCy = switchReq.from.centerY()
                    val caughtIdx = retracting.indexOfFirst { it.appIndex >= 0 && it.appIndex == switchReq.appIndex }
                    if (caughtIdx >= 0) {
                        val caught = retracting.removeAt(caughtIdx)
                        newStartF = caught.curF.coerceIn(0.05f, 1f)
                        newStartCx = caught.cxSpring.value
                        newStartCy = caught.cySpring.value
                    }

                    curFrom = switchReq.from
                    curIcon = switchReq.icon
                    curBgColor = switchReq.bgColor
                    curAppIdx = switchReq.appIndex
                    curToken = switchReq.token
                    iconBaseSide = minOf(curFrom.width(), curFrom.height())
                    iconCx = curFrom.centerX()
                    iconCy = curFrom.centerY()
                    startMs = now

                    fSpring.stiffness = IconMorph.SPRING_STIFFNESS
                    fSpring.dampingRatio = IconMorph.SPRING_DAMPING
                    cxSpring.stiffness = IconMorph.OPEN_POS_STIFFNESS
                    cxSpring.dampingRatio = IconMorph.OPEN_POS_DAMPING
                    cySpring.stiffness = IconMorph.OPEN_POS_STIFFNESS
                    cySpring.dampingRatio = IconMorph.OPEN_POS_DAMPING
                    fSpring.snap(newStartF, now)
                    fSpring.retarget(0f, now, addVelocity = -IconMorph.OPEN_INIT_VELOCITY * newStartF)
                    cxSpring.snap(newStartCx, now)
                    cxSpring.retarget(areaCx, now, addVelocity = (areaCx - newStartCx) * 3.4f)
                    cySpring.snap(newStartCy, now)
                    cySpring.retarget(areaCy, now, addVelocity = (areaCy - newStartCy) * 3.4f)
                    lastMode = Mode.OPEN_CARD

                    val hiddenNow = LinkedHashSet<Int>()
                    if (curAppIdx >= 0) hiddenNow.add(curAppIdx)
                    for (rc in retracting) if (rc.appIndex >= 0) hiddenNow.add(rc.appIndex)
                    pendingHiddenNotify = hiddenNow
                }

                // Recompute elapsed AFTER switchReq resets startMs so multi-tap switches never trigger SPRING_MAX_MS on frame 1!
                val elapsed = now - startMs

                // Hold close at full screen (0..976) for the ~12ms until ShellSheet posts its first blurred frame
                // so the raw unblurred clock underneath can NEVER flash through on fast flings!
                val waitingForDrawer = (curMode == Mode.CLOSE_DRAG || curMode == Mode.CLOSE_COMMIT) &&
                    readyFn != null && !readyFn() && elapsed < DRAWER_READY_MAX_MS
                if (waitingForDrawer && curMode == Mode.CLOSE_COMMIT) {
                    synchronized(lock) { if (threadGen == myThreadGen) springArmed = false }
                }

                val f: Float
                val cx: Float
                val cy: Float
                var springDone = false
                when {
                    waitingForDrawer -> {
                        f = 0f
                        cx = areaCx
                        cy = areaCy
                    }
                    curMode == Mode.OPEN_CARD || curMode == Mode.OPEN_LIVE -> {
                        if (needArm && (lastMode == null || lastMode == Mode.INTERRUPT_DRAG)) {
                            fSpring.stiffness = IconMorph.SPRING_STIFFNESS
                            fSpring.dampingRatio = IconMorph.SPRING_DAMPING
                            cxSpring.stiffness = IconMorph.OPEN_POS_STIFFNESS
                            cxSpring.dampingRatio = IconMorph.OPEN_POS_DAMPING
                            cySpring.stiffness = IconMorph.OPEN_POS_STIFFNESS
                            cySpring.dampingRatio = IconMorph.OPEN_POS_DAMPING

                            if (lastMode == null) {
                                // Launch already carrying momentum smoothly toward full screen (including mid-air catch!).
                                val startF = currentF.coerceIn(0.02f, 1f)
                                val startCx = currentCx
                                val startCy = currentCy
                                fSpring.snap(startF, now)
                                fSpring.retarget(0f, now, addVelocity = -IconMorph.OPEN_INIT_VELOCITY * startF)
                                cxSpring.snap(startCx, now)
                                cxSpring.retarget(areaCx, now, addVelocity = (areaCx - startCx) * 3.4f)
                                cySpring.snap(startCy, now)
                                cySpring.retarget(areaCy, now, addVelocity = (areaCy - startCy) * 3.4f)
                            } else {
                                // User pulled back down after grabbing mid-open: spring smoothly back to full screen.
                                val startF = currentF.coerceIn(0f, 1f)
                                val dist = startF.coerceAtLeast(0.01f)
                                val launchVelF = minOf(armVelF, smoothedVelF, -IconMorph.CLOSE_MIN_VELOCITY * dist)
                                    .coerceAtLeast(-IconMorph.CLOSE_MAX_VELOCITY * dist)
                                fSpring.snap(startF, now)
                                fSpring.retarget(0f, now, addVelocity = launchVelF)
                                cxSpring.snap(currentCx, now)
                                cxSpring.retarget(areaCx, now, addVelocity = pickFlingVelocity(armVelX, smoothedVelX) * 0.45f)
                                cySpring.snap(currentCy, now)
                                cySpring.retarget(areaCy, now, addVelocity = pickFlingVelocity(armVelY, smoothedVelY) * 0.45f)
                            }
                        }
                        f = fSpring.step(now).coerceIn(0f, 1.04f)
                        cx = cxSpring.step(now)
                        cy = cySpring.step(now)
                        val posClose = kotlin.math.abs(cx - areaCx) <= 1.0f && kotlin.math.abs(cy - areaCy) <= 1.0f
                        // Wait until the expanding card actually reaches edge-to-edge full screen (f <= 0.002f)
                        // before releasing the drawer underneath -> zero bottom/corner app bleed!
                        val visuallyExpanded = (fSpring.settled && cxSpring.settled && cySpring.settled) ||
                            (f <= 0.002f && posClose) ||
                            (lastMode != Mode.INTERRUPT_DRAG && intAtMs == 0L && elapsed >= SPRING_MAX_MS)
                        springDone = visuallyExpanded
                        if (visuallyExpanded) {
                            synchronized(lock) {
                                if (gen == curToken && !expanded) {
                                    expanded = true
                                    (lock as Object).notifyAll()
                                }
                            }
                        }
                    }
                    curMode == Mode.CLOSE_DRAG || curMode == Mode.INTERRUPT_DRAG -> {
                        // Ultra-smooth 120Hz exponential 2D chase so finger motion feels liquid & alive.
                        val freshDrag = lastMode != curMode
                        val prevF = if (freshDrag) currentF else smoothedF
                        val prevCx = if (freshDrag) currentCx else smoothedCx
                        val prevCy = if (freshDrag) currentCy else smoothedCy
                        val k = 1f - kotlin.math.exp(-dtSec / 0.018f)
                        val nextF = prevF + (targetDragF - prevF) * k
                        val nextCx = prevCx + (targetDragCx - prevCx) * k
                        val nextCy = prevCy + (targetDragCy - prevCy) * k
                        if (freshDrag) {
                            smoothedVelF = 0f
                            smoothedVelX = 0f
                            smoothedVelY = 0f
                        } else if (now - lastDragMs > 55L) {
                            smoothedVelF *= 0.65f
                            smoothedVelX *= 0.65f
                            smoothedVelY *= 0.65f
                        } else {
                            smoothedVelF = 0.55f * ((nextF - prevF) / dtSec) + 0.45f * smoothedVelF
                            smoothedVelX = 0.55f * ((nextCx - prevCx) / dtSec) + 0.45f * smoothedVelX
                            smoothedVelY = 0.55f * ((nextCy - prevCy) / dtSec) + 0.45f * smoothedVelY
                        }
                        smoothedF = nextF
                        smoothedCx = nextCx
                        smoothedCy = nextCy
                        f = nextF.coerceIn(0f, 1f)
                        cx = nextCx
                        cy = nextCy
                    }
                    curMode == Mode.CLOSE_COMMIT -> {
                        if (needArm) {
                            commitStartMs = now
                            fSpring.stiffness = IconMorph.CLOSE_SCALE_STIFFNESS
                            fSpring.dampingRatio = IconMorph.CLOSE_SCALE_DAMPING
                            cxSpring.stiffness = IconMorph.POS_STIFFNESS
                            cxSpring.dampingRatio = IconMorph.POS_DAMPING

                            val startF = currentF.coerceIn(0f, 1f)
                            val dist = (1f - startF).coerceAtLeast(0.01f)
                            val launchVelF = maxOf(armVelF, smoothedVelF, IconMorph.CLOSE_MIN_VELOCITY * dist)
                                .coerceAtMost(IconMorph.CLOSE_MAX_VELOCITY * dist)
                            // Same speed and smooth feel as opening, varied gently by fling direction/speed
                            // with only a tiny micro-cushion at the very end.
                            val rawVx = pickFlingVelocity(armVelX, smoothedVelX)
                            val launchVx = (rawVx * 0.42f).coerceIn(-MAX_SIDE_VARIATION_PX_S, MAX_SIDE_VARIATION_PX_S)
                            val rawVy = pickFlingVelocity(armVelY, smoothedVelY)
                            val upSpeed = -rawVy
                            val launchVy = if (upSpeed >= IconMorph.UP_FLING_JUMP_THRESHOLD) {
                                cySpring.stiffness = IconMorph.POS_STIFFNESS
                                cySpring.dampingRatio = IconMorph.POS_DAMPING
                                -((upSpeed - IconMorph.UP_FLING_JUMP_THRESHOLD * 0.65f) * 0.45f).coerceAtMost(1_350f)
                            } else {
                                cySpring.stiffness = IconMorph.VERT_NORMAL_STIFFNESS
                                cySpring.dampingRatio = IconMorph.VERT_NORMAL_DAMPING
                                val towardIcon = iconCy - currentCy
                                when {
                                    towardIcon < 0f -> rawVy.coerceIn(towardIcon * 4.5f, 0f)
                                    towardIcon > 0f -> rawVy.coerceIn(0f, towardIcon * 4.5f)
                                    else -> 0f
                                }
                            }

                            fSpring.snap(startF, now)
                            fSpring.retarget(1f, now, addVelocity = launchVelF)
                            cxSpring.snap(currentCx, now)
                            cxSpring.retarget(iconCx, now, addVelocity = launchVx)
                            cySpring.snap(currentCy, now)
                            cySpring.retarget(iconCy, now, addVelocity = launchVy)
                        }
                        val rawF = fSpring.step(now).coerceIn(0f, 1.05f)
                        val rawCx = cxSpring.step(now)
                        val rawCy = cySpring.step(now)
                        val timedOut = commitStartMs > 0L && now - commitStartMs >= CLOSE_MAX_MS
                        val landed = (fSpring.settled && cxSpring.settled && cySpring.settled) ||
                            (kotlin.math.abs(rawF - 1f) <= 0.002f &&
                                kotlin.math.abs(rawCx - iconCx) <= 0.8f &&
                                kotlin.math.abs(rawCy - iconCy) <= 0.8f) ||
                            timedOut
                        springDone = landed
                        if (landed) {
                            f = 1f; cx = iconCx; cy = iconCy
                        } else {
                            f = rawF; cx = rawCx; cy = rawCy
                        }
                    }
                    else -> {
                        if (needArm) {
                            commitStartMs = now
                            fSpring.stiffness = IconMorph.SPRING_STIFFNESS
                            fSpring.dampingRatio = IconMorph.SPRING_DAMPING
                            cxSpring.stiffness = IconMorph.OPEN_POS_STIFFNESS
                            cxSpring.dampingRatio = IconMorph.OPEN_POS_DAMPING
                            cySpring.stiffness = IconMorph.OPEN_POS_STIFFNESS
                            cySpring.dampingRatio = IconMorph.OPEN_POS_DAMPING

                            val startF = currentF.coerceIn(0f, 1f)
                            val dist = startF.coerceAtLeast(0.01f)
                            val launchVelF = minOf(armVelF, smoothedVelF, -IconMorph.CLOSE_MIN_VELOCITY * dist)
                                .coerceAtLeast(-IconMorph.CLOSE_MAX_VELOCITY * dist)
                            fSpring.snap(startF, now)
                            fSpring.retarget(0f, now, addVelocity = launchVelF)
                            cxSpring.snap(currentCx, now)
                            cxSpring.retarget(areaCx, now, addVelocity = pickFlingVelocity(armVelX, smoothedVelX) * 0.45f)
                            cySpring.snap(currentCy, now)
                            cySpring.retarget(areaCy, now, addVelocity = pickFlingVelocity(armVelY, smoothedVelY) * 0.45f)
                        }
                        val rawF = fSpring.step(now).coerceIn(0f, 1f)
                        val rawCx = cxSpring.step(now)
                        val rawCy = cySpring.step(now)
                        val timedOut = commitStartMs > 0L && now - commitStartMs >= CLOSE_MAX_MS
                        val landed = (fSpring.settled && cxSpring.settled && cySpring.settled) ||
                            (rawF <= 0.002f && kotlin.math.abs(rawCx - areaCx) <= 0.8f && kotlin.math.abs(rawCy - areaCy) <= 0.8f) ||
                            timedOut
                        springDone = landed
                        if (landed) {
                            f = 0f; cx = areaCx; cy = areaCy
                        } else {
                            f = rawF; cx = rawCx; cy = rawCy
                        }
                    }
                }
                lastMode = curMode
                finalMode = curMode
                activeF = f
                activeCx = cx
                activeCy = cy

                synchronized(lock) {
                    if (gen == curToken && pendingSwitch == null) {
                        currentF = f
                        currentCx = cx
                        currentCy = cy
                    }
                }

                // Step any retracting cards from Vivo rapid multi-tap switches; remove landed ones & unhide their drawer icon.
                var minRetractF = 1f
                if (retracting.isNotEmpty()) {
                    var removedAny = false
                    val it = retracting.iterator()
                    while (it.hasNext()) {
                        val rc = it.next()
                        val rfVal = rc.fSpring.step(now).coerceIn(0f, 1.04f)
                        val rxVal = rc.cxSpring.step(now)
                        val ryVal = rc.cySpring.step(now)
                        rc.curF = rfVal
                        if (rfVal < minRetractF) minRetractF = rfVal
                        val rcLanded = (rc.fSpring.settled && rc.cxSpring.settled && rc.cySpring.settled) ||
                            (kotlin.math.abs(rfVal - 1f) <= 0.004f &&
                                kotlin.math.abs(rxVal - rc.from.centerX()) <= 1.2f &&
                                kotlin.math.abs(ryVal - rc.from.centerY()) <= 1.2f) ||
                            now - rc.startMs >= CLOSE_MAX_MS
                        if (rcLanded) {
                            it.remove()
                            removedAny = true
                        }
                    }
                    if (removedAny && hiddenCb != null) {
                        val hiddenNow = LinkedHashSet<Int>()
                        if (curAppIdx >= 0) hiddenNow.add(curAppIdx)
                        for (rc in retracting) if (rc.appIndex >= 0) hiddenNow.add(rc.appIndex)
                        runCatching { hiddenCb(hiddenNow) }
                    }
                }

                // Progressively blur on open (0 -> 1) and unblur on close (1 -> 0).
                if (blurCb != null) {
                    val effectiveF = minOf(f.coerceIn(0f, 1f), minRetractF.coerceIn(0f, 1f))
                    val blurAmount = when {
                        canAt > 0L -> 0f
                        curMode == Mode.CLOSE_COMMIT && springDone -> 0f
                        else -> (1f - effectiveF)
                    }
                    blurCb(blurAmount)
                }

                // Drive live PrivateDisplay + full-screen pure-black backing ATOMICALLY in ONE transaction!
                if (curPd != null && (curMode == Mode.OPEN_LIVE || curMode == Mode.INTERRUPT_DRAG || curMode == Mode.CLOSE_DRAG || curMode == Mode.CLOSE_COMMIT || curMode == Mode.CLOSE_CANCEL)) {
                    curPd.applyMorphFraction(f, cx, cy, bgSc)
                }

                val fadeOut = when {
                    canAt > 0L -> {
                        val u = ((now - canAt) / CANCEL_FADE_MS.toFloat()).coerceIn(0f, 1f)
                        1f - u * u * (3f - 2f * u)
                    }
                    curMode == Mode.OPEN_CARD && revAt > 0L && (springDone || f <= 0.015f) -> {
                        val u = ((now - revAt) / REVEAL_FADE_MS.toFloat()).coerceIn(0f, 1f)
                        1f - u * u * (3f - 2f * u)
                    }
                    curMode == Mode.OPEN_LIVE && !hasCompletion && revAt > 0L && (springDone || f <= 0.015f) -> 0f
                    (curMode == Mode.OPEN_CARD || (curMode == Mode.OPEN_LIVE && !hasCompletion)) && elapsed > MAX_HOLD_MS -> {
                        val u = ((elapsed - MAX_HOLD_MS) / REVEAL_FADE_MS.toFloat()).coerceIn(0f, 1f)
                        1f - u * u * (3f - 2f * u)
                    }
                    else -> 1f
                }

                val m = IconMorph.frame(targetArea, 0, curFrom.left, curFrom.top, curFrom.right, curFrom.bottom, f, cx, cy, screenCornerPx)
                val isDragging = curMode == Mode.CLOSE_DRAG || curMode == Mode.INTERRUPT_DRAG
                val shouldDraw = waitingForDrawer || !isDragging || retracting.isNotEmpty() ||
                    kotlin.math.abs(f - lastDrawnF) > 0.0012f ||
                    lastDrawnCx.isNaN() ||
                    kotlin.math.abs(cx - lastDrawnCx) > 0.4f ||
                    kotlin.math.abs(cy - lastDrawnCy) > 0.4f ||
                    kotlin.math.abs(fadeOut - lastDrawnAlpha) > 0.002f

                if (shouldDraw) {
                    box.set(m.boxLeft, m.boxTop, m.boxRight, m.boxBottom)
                    val lR = m.leftCornerScreen
                    val rR = m.rightCornerScreen
                    radii[0] = lR; radii[1] = lR
                    radii[2] = rR; radii[3] = rR
                    radii[4] = rR; radii[5] = rR
                    radii[6] = lR; radii[7] = lR

                    val canvas: Canvas = if (hardware) {
                        try { s.lockHardwareCanvas() } catch (_: Throwable) { hardware = false; continue }
                    } else s.lockCanvas(null)
                    try {
                        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                        // Draw any retracting cards from Vivo rapid multi-tap switching BEHIND the new opening card!
                        if (retracting.isNotEmpty() && fadeOut > 0.004f) {
                            for (rc in retracting) {
                                val rfClamped = rc.curF.coerceIn(0f, 1f)
                                val rOpenP = 1f - rfClamped
                                val rBubble = if (rc.curF > 1f) (1f - (rc.curF - 1f) * 1.35f).coerceIn(0.91f, 1f) else 1f
                                val rm = IconMorph.frame(
                                    targetArea, 0,
                                    rc.from.left, rc.from.top, rc.from.right, rc.from.bottom,
                                    rc.curF, rc.cxSpring.value, rc.cySpring.value, screenCornerPx,
                                )
                                rBox.set(rm.boxLeft, rm.boxTop, rm.boxRight, rm.boxBottom)
                                val rlR = rm.leftCornerScreen; val rrR = rm.rightCornerScreen
                                rRadii[0] = rlR; rRadii[1] = rlR
                                rRadii[2] = rrR; rRadii[3] = rrR
                                rRadii[4] = rrR; rRadii[5] = rrR
                                rRadii[6] = rlR; rRadii[7] = rlR
                                val ricx = rBox.left + rBox.width() * (0.5f + (usableRatioX - 0.5f) * rOpenP)
                                val ricy = rBox.centerY()
                                val rBaseSide = minOf(rc.from.width(), rc.from.height())
                                val rIconSide = rBaseSide * rBubble * (1f + 0.50f * rOpenP)
                                val rHalfW = maxOf(ricx - rBox.left, rBox.right - ricx)
                                val rHalfH = maxOf(ricy - rBox.top, rBox.bottom - ricy)
                                val rCoverSide = maxOf(rHalfW, rHalfH) * 2f * (1f + 0.14f * rOpenP)
                                val rBlend = smoothstep(0f, 110f, (now - rc.startMs).toFloat())
                                val rDrawSide = rIconSide + (rCoverSide - rIconSide) * rBlend
                                val rIcFade = smoothstep(0.18f, 0.52f, rfClamped)
                                val rBgT = 1f - smoothstep(0.52f, 0.68f, rfClamped) * rBlend
                                val rBgA = Math.round(255f * rBgT * fadeOut).coerceIn(0, 255)
                                val rNeedsClip = rBgA > 0 || rfClamped < 0.99f
                                if (rNeedsClip) {
                                    rClipPath.rewind()
                                    rClipPath.addRoundRect(rBox, rRadii, Path.Direction.CW)
                                    canvas.save()
                                    canvas.clipPath(rClipPath)
                                }
                                if (rBgA > 0) {
                                    cardPaint.color = (rc.bgColor and 0x00FFFFFF) or (rBgA shl 24)
                                    canvas.drawRect(rBox, cardPaint)
                                }
                                if (rc.icon != null) {
                                    val rIcA = Math.round(255f * rIcFade * fadeOut).coerceIn(0, 255)
                                    if (rIcA > 0) {
                                        iconBox.set(
                                            ricx - rDrawSide * 0.5f,
                                            ricy - rDrawSide * 0.5f,
                                            ricx + rDrawSide * 0.5f,
                                            ricy + rDrawSide * 0.5f,
                                        )
                                        iconPaint.alpha = rIcA
                                        canvas.drawBitmap(rc.icon, null, iconBox, iconPaint)
                                        iconPaint.alpha = 255
                                    }
                                }
                                if (rNeedsClip) canvas.restore()
                            }
                        }
                        val fClamped = f.coerceIn(0f, 1f)
                        val openProgress = 1f - fClamped
                        val bubble = if (f > 1f) (1f - (f - 1f) * 1.35f).coerceIn(0.91f, 1f) else 1f
                        // 1:1 symmetric usable-space icon center & proportional size shared by BOTH open and close:
                        // - At f = 1 (in drawer): exact center & size of the resting icon slot.
                        // - At f = 0 (full screen): exact center of the usable space aside the cameras.
                        val icx = box.left + box.width() * (0.5f + (usableRatioX - 0.5f) * openProgress)
                        val icy = box.centerY()
                        val iconSide = iconBaseSide * bubble * (1f + 0.50f * openProgress)
                        // Keep the card's solid edge fill 100% opaque until box has converged onto iconBox
                        // (f >= 0.975) so the outer margin NEVER turns translucent grey on the last closing frames.
                        val cardFillT = 1f - smoothstep(0.975f, 0.998f, fClamped)

                        if (curMode == Mode.CLOSE_COMMIT && curPd == null && snapBmp != null && !snapBmp.isRecycled) {
                            val layerA = Math.round(255f * fadeOut).coerceIn(0, 255)
                            if (layerA > 0) {
                                val appA = Math.round(255f * (1f - m.iconAlpha) * fadeOut).coerceIn(0, 255)
                                val icA = Math.round(255f * m.iconAlpha * fadeOut).coerceIn(0, 255)
                                val needsClip = fClamped < 0.99f
                                if (needsClip) {
                                    clipPath.rewind()
                                    clipPath.addRoundRect(box, radii, Path.Direction.CW)
                                    canvas.save()
                                    canvas.clipPath(clipPath)
                                }
                                if (appA > 0) {
                                    if (cutoutFraction > 0f) {
                                        cardPaint.color = (appA shl 24)
                                        canvas.drawRect(box, cardPaint)
                                    }
                                    val usableLeft = box.left + box.width() * cutoutFraction
                                    snapRect.set(usableLeft, box.top, box.right, box.bottom)
                                    snapPaint.alpha = appA
                                    canvas.drawBitmap(snapBmp, null, snapRect, snapPaint)
                                    snapPaint.alpha = 255
                                }
                                if (icA > 0 && curIcon != null) {
                                    val halfW = maxOf(icx - box.left, box.right - icx)
                                    val halfH = maxOf(icy - box.top, box.bottom - icy)
                                    val coverSide = maxOf(halfW, halfH) * 2f * (1f + 0.14f * openProgress)
                                    iconBox.set(
                                        icx - coverSide * 0.5f,
                                        icy - coverSide * 0.5f,
                                        icx + coverSide * 0.5f,
                                        icy + coverSide * 0.5f,
                                    )
                                    iconPaint.alpha = icA
                                    canvas.drawBitmap(curIcon, null, iconBox, iconPaint)
                                    iconPaint.alpha = 255
                                }
                                if (needsClip) canvas.restore()
                            }
                        } else if (curMode == Mode.OPEN_CARD || curPd == null) {
                            val layerA = Math.round(255f * fadeOut).coerceIn(0, 255)
                            if (layerA > 0) {
                                // At full-bleed (f <= 0.003f) cover 0..976x0..596 corner-to-corner (physical glass
                                // rounds the bezel corners) so underlying unrounded app corners never peek out!
                                val fullBleed = curMode == Mode.OPEN_CARD && fClamped <= 0.003f
                                val savedLayer = if (layerA < 255) {
                                    canvas.saveLayerAlpha(
                                        if (fullBleed) 0f else box.left - 2f,
                                        if (fullBleed) 0f else box.top - 2f,
                                        if (fullBleed) rear.widthPx.toFloat() else box.right + 2f,
                                        if (fullBleed) rear.heightPx.toFloat() else box.bottom + 2f,
                                        layerA,
                                    )
                                } else -1
                                val interruptingCard = curMode != Mode.OPEN_CARD
                                val halfW = maxOf(icx - box.left, box.right - icx)
                                val halfH = maxOf(icy - box.top, box.bottom - icy)
                                val coverSide = maxOf(halfW, halfH) * 2f * (1f + 0.14f * openProgress)
                                // When interrupting an OPEN_CARD mid-flight, smoothly blend icon size from
                                // proportional open icon -> full-bleed coverSide over 110ms (zero grab jump, zero landing snap!).
                                val coverBlend = if (interruptingCard && intAtMs > 0L) {
                                    smoothstep(0f, 110f, (now - intAtMs).toFloat())
                                } else 0f
                                val drawSide = iconSide + (coverSide - iconSide) * coverBlend
                                val icFade = smoothstep(0.18f, 0.52f, fClamped)
                                // Once full-bleed icon is 100% opaque, drop solid bg behind it so resting icon never flashes a border.
                                val bgT = if (interruptingCard) {
                                    1f - smoothstep(0.52f, 0.68f, fClamped) * coverBlend
                                } else {
                                    cardFillT
                                }
                                val bgA = Math.round(255f * bgT).coerceIn(0, 255)
                                val needsClip = !fullBleed && (bgA > 0 || fClamped < 0.99f)
                                if (needsClip) {
                                    clipPath.rewind()
                                    clipPath.addRoundRect(box, radii, Path.Direction.CW)
                                    canvas.save()
                                    canvas.clipPath(clipPath)
                                }
                                if (bgA > 0) {
                                    cardPaint.color = (curBgColor and 0x00FFFFFF) or (bgA shl 24)
                                    if (fullBleed) {
                                        canvas.drawRect(0f, 0f, rear.widthPx.toFloat(), rear.heightPx.toFloat(), cardPaint)
                                    } else {
                                        canvas.drawRect(box, cardPaint)
                                    }
                                }
                                if (curIcon != null) {
                                    val icA = Math.round(255f * icFade).coerceIn(0, 255)
                                    if (icA > 0) {
                                        iconBox.set(
                                            icx - drawSide * 0.5f,
                                            icy - drawSide * 0.5f,
                                            icx + drawSide * 0.5f,
                                            icy + drawSide * 0.5f,
                                        )
                                        iconPaint.alpha = icA
                                        canvas.drawBitmap(curIcon, null, iconBox, iconPaint)
                                        iconPaint.alpha = 255
                                    }
                                }
                                if (needsClip) canvas.restore()
                                if (savedLayer >= 0) canvas.restoreToCount(savedLayer)
                            }
                        } else {
                            // Live mode (OPEN_LIVE, CLOSE_DRAG, CLOSE_COMMIT, CLOSE_CANCEL):
                            // The morphing rounded rectangle IS the app icon itself (center-crop full bleed
                            // anchored at the usable-space center, NO mismatched colored box around the icon!).
                            // Converges smoothly to exact `1.0x` at `f = 1.0` so there is zero border or snap.
                            val icA = Math.round(255f * m.iconAlpha * fadeOut).coerceIn(0, 255)
                            if (icA > 0 && curIcon != null) {
                                val needsClip = fClamped < 0.99f
                                if (needsClip) {
                                    clipPath.rewind()
                                    clipPath.addRoundRect(box, radii, Path.Direction.CW)
                                    canvas.save()
                                    canvas.clipPath(clipPath)
                                }
                                val halfW = maxOf(icx - box.left, box.right - icx)
                                val halfH = maxOf(icy - box.top, box.bottom - icy)
                                // Slight over-zoom while rectangular (`f < 1`) keeps the icon's opaque body
                                // covering 100% of the rounded corners, relaxing smoothly to 1.000 at f = 1.0.
                                val coverSide = maxOf(halfW, halfH) * 2f * (1f + 0.14f * openProgress)
                                iconBox.set(
                                    icx - coverSide * 0.5f,
                                    icy - coverSide * 0.5f,
                                    icx + coverSide * 0.5f,
                                    icy + coverSide * 0.5f,
                                )
                                iconPaint.alpha = icA
                                canvas.drawBitmap(curIcon, null, iconBox, iconPaint)
                                iconPaint.alpha = 255
                                if (needsClip) canvas.restore()
                            }
                        }
                    } finally {
                        s.unlockCanvasAndPost(canvas)
                    }
                    if (!firstFrameSent) {
                        firstFrameSent = true
                        val firstCb = synchronized(lock) {
                            if (threadGen == myThreadGen && cancelAt == 0L) onFirstFrame.also { onFirstFrame = null } else null
                        }
                        firstCb?.let { runCatching { it() } }
                    }
                    pendingHiddenNotify?.let { set ->
                        pendingHiddenNotify = null
                        if (canAt == 0L) hiddenCb?.let { runCatching { it(set) } }
                    }
                    lastDrawnF = f
                    lastDrawnCx = cx
                    lastDrawnCy = cy
                    lastDrawnAlpha = fadeOut
                }

                if (fadeOut <= 0.002f) {
                    if (curMode == Mode.CLOSE_COMMIT) blurCb?.invoke(0f)
                    break
                }
                val liveResumeDone = curMode == Mode.OPEN_LIVE && hasCompletion && retracting.isEmpty()
                val closeCommitDone = curMode == Mode.CLOSE_COMMIT && retracting.isEmpty()
                if (springDone && (closeCommitDone || curMode == Mode.CLOSE_CANCEL || liveResumeDone)) {
                    val preHide: (() -> Unit)?
                    synchronized(lock) {
                        if (threadGen == myThreadGen) {
                            preHide = onBeforeHide
                            onBeforeHide = null
                            completionToRun = onComplete
                            onComplete = null
                        } else {
                            preHide = null
                        }
                    }
                    if (curMode == Mode.CLOSE_COMMIT) blurCb?.invoke(0f)
                    if (preHide != null) {
                        // Reveal the resting drawer icon underneath while Z_CLOSE_ICON is still opaque
                        // on top, then wait ~2 VSyncs so SurfaceFlinger latches it — zero flicker!
                        runCatching { preHide() }
                        runCatching { Thread.sleep(LAND_LATCH_MS) }
                    }
                    break
                }

                val holdingForReveal = curMode == Mode.OPEN_CARD || (curMode == Mode.OPEN_LIVE && !hasCompletion)
                if (waitingForDrawer) {
                    runCatching { Thread.sleep(6L) }
                } else if (curMode == Mode.CLOSE_DRAG || curMode == Mode.INTERRUPT_DRAG) {
                    synchronized(lock) {
                        if (threadGen == myThreadGen && pendingSwitch == null && retracting.isEmpty() &&
                            (mode == Mode.CLOSE_DRAG || mode == Mode.INTERRUPT_DRAG) && cancelAt == 0L &&
                            kotlin.math.abs(dragTargetF - lastDrawnF) <= 0.0012f &&
                            !lastDrawnCx.isNaN() &&
                            kotlin.math.abs(dragTargetCx - lastDrawnCx) <= 0.4f &&
                            kotlin.math.abs(dragTargetCy - lastDrawnCy) <= 0.4f
                        ) {
                            runCatching { (lock as Object).wait(32L) }
                        }
                    }
                } else if (holdingForReveal && springDone && retracting.isEmpty() && revAt == 0L && canAt == 0L && elapsed <= MAX_HOLD_MS) {
                    synchronized(lock) {
                        if (threadGen == myThreadGen && pendingSwitch == null &&
                            (mode == Mode.OPEN_CARD || (mode == Mode.OPEN_LIVE && onComplete == null)) &&
                            revealAt == 0L && cancelAt == 0L
                        ) {
                            val left = (startMs + MAX_HOLD_MS) - SystemClock.uptimeMillis()
                            if (left > 0L) runCatching { (lock as Object).wait(left) }
                        }
                    }
                } else if (!hardware) {
                    runCatching { Thread.sleep(8L) }
                }
            }
        } catch (_: InterruptedException) {
        } catch (e: Throwable) {
            Log.w(TAG, "icon morph overlay failed: ${e.message}")
        } finally {
            val cleanupsToRun: List<() -> Unit>
            synchronized(lock) {
                if (threadGen == myThreadGen) {
                    active = false
                    activeAppIndex = -1
                    expanded = true
                    pendingSwitch = null
                    if (layer === sc) layer = null
                    if (bgLayer === bgSc) bgLayer = null
                    if (cardContainer === containerSc) cardContainer = null
                    if (thread === Thread.currentThread()) thread = null
                    cleanupsToRun = if (deferredCleanups.isNotEmpty()) deferredCleanups.toList().also { deferredCleanups.clear() } else emptyList()
                    (lock as Object).notifyAll()
                } else {
                    cleanupsToRun = emptyList()
                }
            }
            // Detach `pd.layer` cleanly back to ShellLayer.container BEFORE removing `cardContainer`!
            attachedPd?.detachMorphContainer(
                hideLayer = finalMode == Mode.CLOSE_COMMIT,
                keepOnCloseLayer = finalMode == Mode.OPEN_LIVE,
                expectedContainer = containerSc,
            )
            if (sc != null || bgSc != null || containerSc != null) {
                runCatching {
                    SurfaceControl.Transaction().use { tx ->
                        sc?.let { tx.setVisibility(it, false) }
                        bgSc?.let { tx.setVisibility(it, false) }
                        containerSc?.let { tx.setVisibility(it, false) }
                        tx.apply()
                    }
                }
            }
            runCatching { surface?.release() }
            runCatching { bgSurface?.release() }
            runCatching { snapBmp?.recycle() }
            ShellLayer.remove(sc)
            ShellLayer.remove(bgSc)
            ShellLayer.remove(containerSc)
            if (completionToRun != null || cleanupsToRun.isNotEmpty()) {
                val cb = completionToRun
                Thread({
                    cb?.let { runCatching { it() } }
                    cleanupsToRun.forEach { runCatching { it() } }
                }, "portal-morph-done").apply { isDaemon = true; start() }
            }
        }
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun pickFlingVelocity(raw: Float, smoothed: Float): Float {
        val chosen = if (kotlin.math.abs(raw) >= kotlin.math.abs(smoothed)) raw else smoothed
        return chosen.coerceIn(-MAX_FLING_PX_S, MAX_FLING_PX_S)
    }

    /**
     * Samples the icon's true outer edge background color (closest opaque pixels around the perimeter,
     * taking per-channel medians so white/yellow center graphics never wash out colorful icons).
     */
    private fun sampleEdgeBg(icon: Bitmap?): Int {
        if (icon == null || icon.width <= 0 || icon.height <= 0) return DEFAULT_BG
        val w = icon.width; val h = icon.height
        val rs = IntArray(48); val gs = IntArray(48); val bs = IntArray(48)
        var count = 0
        fun take(x: Int, y: Int) {
            if (count >= rs.size) return
            val px = icon.getPixel(x.coerceIn(0, w - 1), y.coerceIn(0, h - 1))
            if (Color.alpha(px) >= 220) {
                rs[count] = Color.red(px)
                gs[count] = Color.green(px)
                bs[count] = Color.blue(px)
                count++
            }
        }
        // Scan inward from the outer edge on all 4 sides (avoiding the rounded corners) to hit the true background ring.
        val inset = (minOf(w, h) * 0.08f).toInt().coerceIn(1, maxOf(1, minOf(w, h) / 6))
        val spanStartX = (w * 0.28f).toInt(); val spanEndX = (w * 0.72f).toInt()
        val spanStartY = (h * 0.28f).toInt(); val spanEndY = (h * 0.72f).toInt()
        val stepX = maxOf(1, (spanEndX - spanStartX) / 6)
        val stepY = maxOf(1, (spanEndY - spanStartY) / 6)
        for (x in spanStartX..spanEndX step stepX) {
            take(x, inset)
            take(x, h - 1 - inset)
        }
        for (y in spanStartY..spanEndY step stepY) {
            take(inset, y)
            take(w - 1 - inset, y)
        }
        if (count < 4) {
            val sx = maxOf(1, w / 6); val sy = maxOf(1, h / 6)
            for (y in sy until h step sy) {
                for (x in sx until w step sx) take(x, y)
            }
        }
        if (count == 0) return DEFAULT_BG
        java.util.Arrays.sort(rs, 0, count)
        java.util.Arrays.sort(gs, 0, count)
        java.util.Arrays.sort(bs, 0, count)
        val mid = count / 2
        return Color.rgb(rs[mid], gs[mid], bs[mid])
    }

    private companion object {
        const val TAG = "NewRearUiRear"
        const val SPRING_MAX_MS = 520L
        const val CLOSE_MAX_MS = 820L
        const val OPEN_WAIT_MAX_MS = 560L
        const val REVEAL_FADE_MS = 105L
        const val CANCEL_FADE_MS = 85L
        const val LAND_LATCH_MS = 36L
        const val DRAWER_READY_MAX_MS = 120L
        const val MAX_HOLD_MS = 4_500L
        const val MAX_FLING_PX_S = 4_600f
        const val MAX_SIDE_VARIATION_PX_S = 1_650f
        /** Minimum morph fraction `f` still eligible for Vivo-style multi-tap switching (~first 175ms of open). */
        const val MULTI_TAP_MIN_F = 0.12f
        const val DEFAULT_BG = 0xFF141418.toInt()
    }
}
