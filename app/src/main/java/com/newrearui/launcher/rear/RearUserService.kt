package com.newrearui.launcher.rear

import android.content.Context
import android.util.Log
import androidx.core.graphics.drawable.toBitmap
import com.newrearui.launcher.BuildConfig
import com.newrearui.launcher.IRearEvents
import com.newrearui.launcher.IRearFaceCheck
import com.newrearui.launcher.IRearService
import com.newrearui.launcher.Panel
import com.newrearui.launcher.data.RearTimeout
import com.newrearui.launcher.data.StatePayload
import com.newrearui.launcher.rear.SurfaceDump.Where
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.exitProcess

class RearUserService : IRearService.Stub {

    @Suppress("unused") constructor()
    /**
     * Shizuku 13+ hands a Context of our package here: the shell sheet reads the panel's
     * font through its Resources (see ShellFont).
     */
    @Suppress("unused") constructor(context: Context) {
        this.context = context
        RearHaptics.warm(context)
        watchFrontLock()
    }

    private fun shellHaptic(cue: HapticCue) = RearHaptics.play(context, cue)

    override fun migrateComponents() {
        val app = context ?: return
        val current = android.content.ComponentName(app.packageName,
            com.newrearui.launcher.service.NotificationRelay::class.java.name).flattenToString()
        val granted = exec("settings get secure enabled_notification_listeners")
        val previous = com.newrearui.launcher.data.UpgradeIdentity.previousListener(granted, app.packageName, current)
        if (previous != null && execChecked("cmd notification allow_listener ${shellQuote(current)}") is Run.Ok) {
            execChecked("cmd notification disallow_listener ${shellQuote(previous)}")
            Log.i(TAG, "notification access transferred to the current component")
        }
        val oldTiles = exec("settings get secure sysui_qs_tiles").trim()
        val currentTile = android.content.ComponentName(app.packageName,
            com.newrearui.launcher.service.PortalTileService::class.java.name).flattenToString()
        val tiles = com.newrearui.launcher.data.UpgradeIdentity.tiles(oldTiles, app.packageName, currentTile)
        if (tiles != oldTiles) {
            execChecked("settings put secure sysui_qs_tiles ${shellQuote(tiles)}")
        }
        val oldMarker = com.newrearui.launcher.data.UpgradeIdentity.PREVIOUS_DENSITY_MARKER
        val density = exec("settings get global $oldMarker").trim()
        if (density.toIntOrNull() != null) {
            val currentMarker = exec("settings get global $DENSITY_MARKER").trim()
            if (currentMarker == "null" || currentMarker.isEmpty()) {
                if (execChecked("settings put global $DENSITY_MARKER $density") is Run.Ok) {
                    execChecked("settings delete global $oldMarker")
                }
            }
        }
        ensureAudioVolumeAppOps()
    }

    private var context: Context? = null

    /** Volatile: the App Portal's binder calls and the keep-alive read it off the lock. */
    @Volatile private var placedDisplayId = -1

    /** Last payload shown, so the keep-alive can re-place without the app's help. */
    @Volatile private var lastPayload: String = "{}"
    /** Volatile: hide() stops it off [placing], and [adoptPlaced] may start one meanwhile. */
    @Volatile private var keepAlive: Thread? = null

    /**
     * The panel was hidden on purpose (hide(), the onboarding undone, the "panel hidden"
     * toggle) and no show() has come since. hide() only forgets the display and sends an
     * async FINISH, so for a moment the panel's task is still listed on the rear — and an
     * update() or isAlive() racing it adopted it again ([adoptPlaced]), and the keep-alive then
     * re-placed it. Set first thing in hide(), cleared in show().
     */
    @Volatile private var hiddenOnPurpose = false

    /** Consecutive failed attempts to move the panel off the main display. */
    private var strandStrikes = 0

    /** When the panel was last rebuilt from scratch, for the cooldown below. */
    private var lastReplaceAt = 0L

    /**
     * A thread whose body cannot kill the process: anything it throws, an Error too, is logged
     * and that thread's work ends. An uncaught throwable in any thread kills app_process, and
     * the sheet, the frame and the guest's watch with it.
     */
    private inline fun guarded(crossinline body: () -> Unit): Thread = Thread {
        try { body() } catch (e: Throwable) { Log.e(TAG, "a shell thread (${Thread.currentThread().name}) failed", e) }
    }

    /** An executor's thread, as [guarded]: a task that throws ends that thread, never the process. */
    private fun guardedThread(name: String, r: Runnable): Thread =
        Thread({
            try { r.run() } catch (e: Throwable) { Log.e(TAG, "a shell worker ($name) failed", e) }
        }, name).apply { isDaemon = true }

    init {
        // The last chance: whatever still escapes takes our layers off the rear, at once and in
        // order, before the process dies (a dying process takes them too, but not as tidily).
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { Log.e(TAG, "uncaught in ${t.name} — our layers off the rear before the end", e) }
            runCatching { ShellLayer.removeAll() }
            previous?.uncaughtException(t, e)
        }
    }

    override fun destroy() {
        // Going anyway with the process, the token dying with it; said first, so it is seen to.
        synchronized(holdLock) { releaseAodHoldLocked() }
        letGoOfBack("the service is going")
        // The sheet's blocker must not outlive us: an untrusted layer left up takes every
        // touch on the rear. On this thread, since the process exits right after.
        closeSheetNow("the service is going", sync = true)
        stopTouchWatch()
        stopVolumeKeyWatch()
        // A private display's first, while its layer is still there to be let go of in order.
        keepAlive?.interrupt()
        keepAlive = null
        stopFrontWatch()
        stopBandTaps()
        stopRecording("service destroy")
        closePrivate("the service is going")
        // Every layer of ours off the rear now, in one transaction, before the exit.
        ShellLayer.removeAll()
        // The guest's density must not outlive the service that set it. Closed first, so
        // nothing re-applies one between this restore and the exit; and nothing read means
        // nothing was ever set, so no first read just to find that out.
        synchronized(densityLock) {
            densityClosed = true
            if (densityRead) {
                rereadNotBefore = 0L
                applyDensity(null, "the service is going")
                // One more go if it did not take. Past that there is nothing more to do here:
                // the marker setting is still written, so the next start finds the override
                // listed as ours and restores it (see readDensity).
                if (currentDensity != baselineDensity || !densityKnown) applyDensity(null, "the service is going (retry)")
            }
        }
        recordWatchThread?.let { runCatching { it.join(2_000L) } }
        frontLockWatchThread?.interrupt()
        // DPI changes not yet handed on go now, or they are lost with us.
        flushDpi(all = true)
        flushWidth(all = true)
        flushRotation()
        guestRef.set(null)
        runCatching {
            noRestrictWorker.shutdown()
            noRestrictWorker.awaitTermination(1_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        runSyncNoRestrict()
        exitProcess(0)
    }

    /**
     * Whether the panel is actually THERE — composited on the rear display, not merely
     * recorded as a task.
     *
     * This used to be `taskId() > 0`, and that is the hole the panel kept falling into:
     * observed on device with RearActivity's window reporting mDisplayId=1 while
     * SurfaceFlinger composited it on NEITHER display, and the rear panel showed MIUI's
     * SubScreenLauncher. The task existed the whole time, so the watchdog read ALIVE
     * and never respawned — the panel stayed silently gone until someone noticed.
     *
     * Task existence answers "did something get created", which is not the question.
     * The question is "is the user looking at it", and composition is the only signal
     * on this device that answers it honestly.
     *
     * Only a DEFINITE false counts as dead. `null` means the layer is composited
     * nowhere, which is genuinely ambiguous: it is what a silently-dead panel looks
     * like, but it is ALSO what a blanked display looks like, because SurfaceFlinger
     * stops listing HWC layers for a display that is not being composed. Treating
     * unknown as dead made every screen-off look like a death and respawned the panel
     * through `am start` on display 0 — which is the takeover this whole area exists to
     * prevent. Ambiguity has to resolve to "leave it alone".
     */
    override fun isAlive(): Boolean {
        if (taskId() <= 0) return false
        // A guest app in front of the panel is the panel kept behind ON PURPOSE. Read as
        // DISPLACED it is "dead" to the app's own watchdog, which then re-places the panel
        // over the guest within twenty seconds. Whether the guest is still really there is
        // the keep-alive's to check, every tick (GuestGate), and it re-places the panel
        // itself when the guest goes.
        if (guest != null) return true
        // NOWHERE counts as alive: an asleep panel is not a broken one, and treating it
        // as dead is what once turned every screen-off into a relaunch. DISPLACED does
        // not — the task existing is exactly what makes that failure invisible.
        return when (panelWhere()) {
            // There, with its task: this service may not be the one that placed it (see
            // [adoptPlaced]).
            Where.REAR, Where.NOWHERE -> { adoptPlaced(Panel.DISPLAY_ID, "isAlive"); true }
            // Behind the camera this panel's own button opened: kept there on purpose, as it is
            // behind a guest — read as dead, the app's watchdog re-placed the panel over the
            // camera and closed it (cameraInFront).
            Where.DISPLACED -> cameraInFront(Panel.DISPLAY_ID)
            Where.MAIN -> false
        }
    }

    /**
     * The panel found on the rear by a service that did not put it there — the app was
     * reinstalled, or this process restarted, with the panel left up. The app then only
     * update()s it (it reads alive), so [show] never runs, [placedDisplayId] stays -1,
     * and with it [touchWanted]: no touch watch, no pull, until the app restarts.
     * Measured on device after a reinstall. So whatever finds the panel placed adopts it
     * here: the display recorded, the touch watch started, and the keep-alive [show]
     * would have started. Once only — a panel already recorded is left alone, and
     * [hide] still clears it. Never a panel hidden on purpose ([hiddenOnPurpose]): its task
     * lingers a moment after hide(), and adopting it brought it back.
     */
    private fun adoptPlaced(displayId: Int, why: String) {
        if (displayId < 0 || placedDisplayId >= 0 || hiddenOnPurpose) return
        synchronized(placing) {
            if (placedDisplayId >= 0 || hiddenOnPurpose) return
            placedDisplayId = displayId
            Log.i(TAG, "the panel is already on display $displayId ($why) — adopting it")
            startKeepAlive(displayId)
            // hide() sets the flag before it tears down, off this lock: one that came in since
            // the look above is undone here, or — later than this look — by hide() itself.
            if (hiddenOnPurpose) {
                placedDisplayId = -1
                keepAlive?.interrupt()
                keepAlive = null
                return
            }
        }
        syncStrip()
        syncTouchWatch()
    }

    override fun hide() {
        // All of it under [placing], the lock place()/launchGuestNow() hold for their whole
        // run: a placement in flight either finishes first and is torn down here, or sees
        // hiddenOnPurpose and stops. Clearing outside the lock let place() re-publish
        // placedDisplayId, the strip and the touch watch after hide had cleared them.
        synchronized(placing) {
            // First: nothing may adopt the panel back from here (adoptPlaced).
            hiddenOnPurpose = true
            synchronized(lockGuard) { rearLock.dark() }
            // The panel's ACTION_FINISH is the app's to send (ShizukuBridge.hide): the panel's
            // receiver takes nothing from outside the app — once exported for this shell uid,
            // any app on the phone could feed it fake state or take it down.
            placedDisplayId = -1
            // Nothing of ours on the rear any more: no touches read, no sheet over it.
            strip.hide()
            syncTouchWatch()
            closeSheetNow("the panel was hidden")
            // A hidden panel is a panel nobody wants back: the keep-alive would otherwise read
            // the empty rear display as "taken" and re-place it within a tick.
            keepAlive?.interrupt()
            keepAlive = null
            // And with the keep-alive gone nothing would ever see a guest leave, so its frame
            // and its watcher would run on for good. The guest app itself is left where it is.
            if (guest != null) dropGuest("the panel was hidden")
            (placing as java.lang.Object).notifyAll()
            // dropGuest resets it when there was a guest; this covers there being none.
            syncDensity("the panel was hidden")
        }
    }

    /**
     * Oneway (IRearService): the app calls it from its main thread, and this runs execs (the
     * broadcast, perhaps `am stack list`, perhaps `wm density`) that took that thread with it.
     */
    override fun update(payload: String) {
        // Kept like show()'s, so a later show(lastPayload) — endGuest's — does not bring
        // back an older config (its portalDpi with it).
        lastPayload = payload
        styleFrame(payload)
        // The panel gets the payload from the app itself (ShizukuBridge.update) — see hide().
        // Only update()d, a panel this service did not place would never be recorded
        // ([adoptPlaced]). One `am stack list`, and only until it is.
        if (placedDisplayId < 0) {
            val list = exec("am stack list")
            val task = StackList.parseTaskId(list, PKG, OwnPanel.ACTIVITY)
            if (task > 0 && GuestTask.byId(list, task)?.display == Panel.DISPLAY_ID) adoptPlaced(Panel.DISPLAY_ID, "update")
        }
    }

    /**
     * Whether the panel is asleep on purpose.
     *
     * Volatile because the keep-alive thread reads it and a binder thread writes it.
     */
    @Volatile private var dozing = false
    @Volatile private var panelAod = false

    /** When the panel last said it had drawn after resuming (elapsedRealtime); 0 before. */
    @Volatile private var panelDrawnAt = 0L

    override fun panelDrawn() {
        panelDrawnAt = android.os.SystemClock.uptimeMillis()
    }

    override fun setDozing(dozing: Boolean) {
        this.dozing = dozing
        if (dozing) cameraHome = null
        // The back going to sleep locks it again (BackLock): the next look asks for the code.
        if (dozing) synchronized(lockGuard) { rearLock.dark() }
        // The panel's own sleep timer can run out while it sits behind a guest; that is
        // not the rear going dark, and the guest on top keeps its frame. A rear that really
        // is dark is seen by the keep-alive (nothing on top) and hides it there.
        val guestOnTop = guest?.onTop == true
        syncStrip()
        // A sheet is never left up over a rear going to sleep: its blocker would outlive it.
        // The banner flies out, not cut: the panel has let go of a rear that is lit yet, a double
        // tap's dim above all, and gone at once it read as broken (the owner, 2026-11-23).
        if (dozing && !guestOnTop) closeSheetNow("the panel is asleep", bannerLeaves = true)
        // Letting go on purpose: the guest hold goes before anything else can see it held.
        if (dozing && !guestOnTop) syncGuestHoldNow()
        // Said by every new panel as it starts: one that has not heard it is covered is told.
        else if (!dozing && panelCovered) tellPanelCovered()
        syncAodHold()
        syncTouchWatch()
        Log.i(TAG, if (dozing) "standing down — the panel is asleep on purpose" else "resuming")
    }

    /**
     * The guest is in front of the panel on the rear, as last seen (the keep-alive and every
     * guest change keep [Guest.onTop]); not one hidden on the front. No command run: the app
     * asks this at the lock, on its main thread, to decide always-on's relight (LockRelight).
     */
    override fun guestOnTop(): Boolean = guest?.let { it.onTop && !it.hiddenOnFront } == true

    /**
     * [wake], unless the other build's panel is on top of [displayId] — then nothing, and
     * false. For what the app process lights on its own (a notification, the charger,
     * always-on after the lock): those are this install's, and the back is not.
     */
    override fun wakeOwn(displayId: Int): Boolean {
        // In a pocket: what the app lights on its own — a notification, the charger, always-on
        // after the lock — would light the back inside it. The app declines these too
        // (ShizukuBridge.wake); this is for an app process new since the pocket began.
        if (pocketed) {
            Log.i(TAG, "pocket: the back is in a pocket — not lighting it")
            return false
        }
        if (otherBuildOnTop(displayId)) return false
        wake(displayId)
        return true
    }

    override fun wake(displayId: Int) {
        // An explicit wake is somebody deciding the panel should be lit, which ends the
        // sleep by definition. Not gated on `dozing` — gating it here would make the
        // notification that wakes a dozing panel the one thing that cannot. The pocket's
        // too: asked for ("Show on the back"), the back is lit, pocket or not, and the app's
        // pocket watch switches it off again if it is still covered.
        dozing = false
        pocketed = false
        syncAodHold()
        syncStrip()
        syncTouchWatch()
        // Required, for a placement that is to end lit. The activity may be created on
        // display 0, where the screen is already on, so FLAG_TURN_SCREEN_ON has nothing
        // to act on; without this the task is placed and focused but the panel stays
        // state=OFF. Which placements are to end lit is PlaceLight's to say, not this.
        exec("input -d $displayId keyevent KEYCODE_WAKEUP")
    }

    /**
     * The back is switched off for a pocket (pocket mode, PocketWatch in the app): [wakeOwn]
     * lights nothing until [pocketEnd], or until an explicit [wake] — somebody asking for the
     * back — ends it. Volatile: binder threads write it and read it.
     */
    @Volatile private var pocketed = false

    /**
     * Switch the rear off now, for a pocket. NOT `input -d <rear> keyevent KEYCODE_SLEEP`:
     * measured on the 17 Pro (SDK 37, OS4), that sleeps power group 0 — the FRONT — whatever
     * display it names. `cmd power sleep --group-id` sleeps one power group alone, at once,
     * and it stays off: "Sleeping power group (groupId=1, uid=2000, reason=application)",
     * the front untouched. Before this the panel only let go of the display, and the back
     * stayed lit in the pocket for HyperOS's ten-second rear timeout.
     *
     * Not over the other build's panel: the back is that install's.
     */
    override fun pocketSleep(displayId: Int): Boolean {
        if (displayId < 0 || otherBuildOnTop(displayId)) return false
        pocketed = true
        if (!sleepPowerGroupNow(displayId, "pocket")) {
            pocketed = false
            return false
        }
        Log.i(TAG, "pocket: the back is covered — switched off")
        return true
    }

    override fun sleepDisplay(displayId: Int): Boolean {
        if (displayId < 0 || otherBuildOnTop(displayId)) return false
        return sleepPowerGroupNow(displayId, "display sleep")
    }

    private fun sleepPowerGroupNow(displayId: Int, reason: String): Boolean {
        synchronized(lockGuard) { rearLock.dark() }
        synchronized(holdLock) { releaseAodHoldLocked() }
        syncGuestHoldNow()
        closeSheetNow("the back is in $reason")
        val run = execChecked("cmd power sleep --group-id ${rearPowerGroup(displayId)}")
        if (run !is Run.Ok) {
            if (reason == "pocket") pocketed = false
            syncAodHold()
            syncGuestHoldNow()
            Log.w(TAG, "$reason: could not switch the back off ($run)")
            return false
        }
        return true
    }

    override fun pocketEnd(displayId: Int, light: Boolean) {
        pocketed = false
        syncAodHold()
        if (!light || displayId < 0) {
            Log.i(TAG, "pocket: called off — the back stays as it is")
            return
        }
        // Asked for, by the pocket coming off it: the ordinary wake, the rear alone.
        Log.i(TAG, "pocket: out of the pocket — switching the back on")
        wake(displayId)
    }

    /**
     * The rear display's power group, for `cmd power sleep --group-id`. The rear is the only
     * display outside the default group on this phone, and it is group 1 — seen in the power
     * manager's own log for it ("goToSleepInternal[groupId =1]") — so 1 it is, not read from
     * `dumpsys display` per sleep: a pocket wants the back off now, not after a dump. The
     * default display is the one display that cannot be the answer: that is the front.
     */
    private fun rearPowerGroup(@Suppress("UNUSED_PARAMETER") displayId: Int): Int = REAR_POWER_GROUP

    /**
     * Whether [displayId] is lit right now. Read before a placement, since afterwards
     * nothing can tell a back that was lit from one the placement lit. Null when it cannot
     * be read (no Context — Shizuku before 13 — or no such display), which PlaceLight takes
     * as dark.
     */
    private fun rearLit(displayId: Int): Boolean? = runCatching {
        context?.getSystemService(android.hardware.display.DisplayManager::class.java)
            ?.getDisplay(displayId)?.state?.let { it == android.view.Display.STATE_ON }
    }.getOrNull()

    /** show() and ensureOnRear() both place; two at once moved the same task twice and the second threw. */
    private val placing = Any()

    /** A recovery: see [place]. The app's watchdog (an older app), the keep-alive and endGuest come here. */
    override fun show(payload: String, displayId: Int) = place(payload, displayId, false)

    /**
     * Place the panel, and end with the rear lit only as [PlaceLight] says: when [light] was
     * asked for, or when it was lit already and the panel is not letting it go.
     *
     * It used to end with an unconditional wake, and every recovery lit the back: a new app
     * process (unbound, so the panel read as dead), an update, a swipe from recents, the
     * keep-alive's "no panel and no task" — measured as a back lit in a pocket after HyperOS
     * restarted the app.
     */
    override fun place(payload: String, displayId: Int, light: Boolean) = synchronized(placing) {
        if (displayId < 0) return@synchronized
        if (!light && hiddenOnPurpose) return@synchronized
        // THE OTHER BUILD HAS THE BACK: a recovery does not take it. Release and dev can both
        // be installed, each with a shell of its own, and each re-placed itself over the other
        // every few seconds. Only a placement somebody asked for in THIS install takes the
        // back over ("Show on the back") — that is how the user switches between them.
        if (!light && otherBuildOnTop(displayId)) return@synchronized
        if (!light && guest?.let { it.task > 0 && !it.landed } == true) return@synchronized
        // FIRST, before anything is started or moved: once the panel's start has gone
        // through, a lit rear and a rear it lit look the same.
        val lightIt = PlaceLight.wake(light, rearLit(displayId), dozing)
        RearKeyboard.showOn(displayId)
        hiddenOnPurpose = false
        lastPayload = payload
        styleFrame(payload)
        startKeepAlive(displayId)
        // A guest on a private display is up over the panel, which is where it should be and
        // reads as anything but placed: our layers cover it in what the rear composes. A recovery
        // re-placing it there changes nothing anyone sees but its own state (the service that lost
        // track of one did, 2026-10-30). Somebody asking for the panel ([light]) goes on below,
        // and that does hide the guest.
        if (!light && guest?.let { it.onPrivate && it.onTop } == true) return@synchronized
        // The cheap path — already placed, just push new numbers — must ALSO require
        // that the panel is genuinely composited. Checking only "same display and the
        // task exists" is how a silently-dead panel became unrecoverable: the task
        // outlives composition, so every subsequent show() took this branch and
        // broadcast an update to a window nobody was drawing, instead of relaunching.
        if (placedDisplayId == displayId && taskId() > 0 && panelWhere() == Where.REAR) {
            // The payload still goes through — the panel should be correct whenever it is
            // next seen — but it is NOT lit for it. A status update is not a reason to
            // wake a display somebody deliberately let go, nor one that went dark by itself.
            update(payload)
            if (lightIt) wake(displayId)
            syncStrip()
            syncTouchWatch()
            return
        }
        // About to come up over the guest, if there is one: it is no longer on top.
        val g = guest
        if (g != null) {
            if (markOnTop(g.task, false)) syncSheetGuest()
            chromeHide()
        }
        // Straight onto the rear display first: the manifest's miui.rear.policy makes
        // HyperOS allow it (ActivityStarterImpl logs "allow app"), so the panel never
        // touches the front screen. HyperOS still aborts the start while the keyguard
        // is locked, for every app outside its own list — then no task appears, and the
        // old way is taken: start on the front screen, move the task across.
        exec("am start --display $displayId -n $PKG/$ACTIVITY --es state ${shellQuote(payload)}")
        var task = pollTaskId()
        // A start HyperOS aborts still leaves a task record for a moment, so one look
        // is not proof; the second, a beat later, is — an aborted start has no task
        // and nothing composited on the rear by then.
        if (task > 0 && panelWhere() == Where.REAR) {
            Thread.sleep(DIRECT_START_SETTLE_MS)
            task = taskId()
        }
        if (task > 0 && panelWhere() == Where.REAR) {
            Log.d(TAG, "task=$task started on display $displayId directly")
        } else {
            if (task <= 0) {
                Log.i(TAG, "start on display $displayId was refused (keyguard?) — starting on the front and moving")
                exec("am start -n $PKG/$ACTIVITY --es state ${shellQuote(payload)}")
                task = pollTaskId()
                if (task <= 0) { Log.e(TAG, "RearActivity task never appeared"); syncDensity("the panel never came up"); return }
            }
            val moved = moveToDisplay(task, displayId)
            Log.d(TAG, "move task=$task -> display=$displayId : $moved")
        }

        // A command that did not complain still proves only that it was accepted, not
        // that the panel is on screen. Confirm with the window manager.
        // Composition-level check first: it is the only one that has never lied.
        // A failed move is now corrected by moving again rather than by tearing the
        // panel down — the user asked for recovery, not eviction, and a second move
        // usually lands when the first did not.
        // Never hide() from here. Both branches used to, and they were the last
        // teardown paths left after verifyPlacement's and the activity's own eviction
        // guard were removed. They fired in the normal case, not an exceptional one:
        // immediately after `am start` the layer is often not composited yet, so
        // panelWhere() answers NOWHERE rather than MAIN, which fell through to a
        // `dumpsys window displays` read (since removed) — the one that has lied in every
        // stranding incident in this project and also simply lags a fresh placement.
        // A false reading there destroyed the panel we had just created, and the
        // watchdog then rebuilt it, which is the panel dying for no reason.
        //
        // A second move is the whole remedy. If it does not take, leaving the activity
        // alone is strictly better than killing it: ensureOnRear() runs every keep-alive
        // tick and will move it later, whereas a finished activity has to be relaunched
        // through display 0.
        if (panelWhere() == Where.MAIN) {
            Log.w(TAG, "compositing on the MAIN display — re-issuing the move")
            moveToDisplay(task, displayId)
            if (lightIt) wake(displayId)
        }
        if (hiddenOnPurpose) return@synchronized
        syncDensity("the panel is placed")
        placedDisplayId = displayId
        if (lightIt) wake(displayId) else Log.i(TAG, "placed on display $displayId — the rear left dark, as it was")
        syncStrip()
        syncTouchWatch()
    }

    /**
     * Launch the system camera onto the rear display.
     *
     * The component and flags are MIUI's own, read off a live trace of opening the rear
     * camera by hand: com.xiaomi.subscreencenter starts com.android.camera/.Camera with
     * these five flags and no extras, and the camera app then brings up its own
     * companion UI on the front by itself. Nothing here has to arrange that half.
     *
     * Launching straight at the rear display works for the camera where it does not for
     * this app's own panel — which needs the start-then-move dance above — because the
     * restriction is on the caller, not the display. From shell uid it is simply allowed.
     *
     * The panel is not dismissed first: the camera stacks on top of it, and closing the
     * camera reveals it again. That is measured behaviour, not an assumption.
     */
    override fun openCamera(displayId: Int) = openCameraWithHome(displayId, null)

    @Volatile private var cameraHome: android.graphics.Bitmap? = null
    /** The blurred home snapshot the close reveals, made once when the camera opens. */
    @Volatile private var cameraBackdrop: android.graphics.Bitmap? = null
    /** A camera task left force-hidden by the last return; cleared before the next launch. */
    @Volatile private var hiddenCameraTask = -1
    /** Serializes a new launch against a return from the previous one hiding its task. */
    private val cameraLock = Any()

    override fun openCameraWithHome(displayId: Int, home: android.graphics.Bitmap?): Boolean {
        if (displayId < 0) return false
        // The back is the camera's from here: a sheet up would sit over it with its blocker.
        closeSheetNow("the camera is opening")
        // Which would come up on the rear under a private display's layer.
        guest?.takeIf { it.onPrivate }?.let { if (markOnTop(it.task, false)) guestBehind(it.pkg) }
        dropCameraWarm()
        // A fresh launch generation FIRST, so a return still animating from the previous
        // close cannot hide or remove the camera we are about to bring up.
        val launchAt = android.os.SystemClock.elapsedRealtime()
        synchronized(cameraLock) {
            cameraLaunched = true
            cameraWasOnTop = false
            cameraLaunchedAt = launchAt
            // The previous return force-hid the camera task; a reused hidden task never draws.
            // Drop it (and any other hidden camera task on this display) so the start makes a
            // fresh, visible one.
            val hidden = hiddenCameraTask
            hiddenCameraTask = -1
            if (hidden > 0) {
                runCatching { exec("am stack remove $hidden") }
                runCatching { TaskShaper.setHidden(hidden, false) }
            }
            runCatching {
                for (entry in GuestTask.entries(exec("am stack list"))) {
                    if (entry.pkg == CAMERA_PACKAGE && entry.display == displayId && entry.visible == false) {
                        exec("am stack remove ${entry.task}")
                        runCatching { TaskShaper.setHidden(entry.task, false) }
                    }
                }
            }
        }
        val plate = if (!dozing && !pocketed) {
            runCatching { CameraReturn.plate(coverStack, geometry) }.getOrNull()
        } else null
        val out = try {
            Log.i(TAG, "camera: opening on display $displayId")
            exec("am start --display $displayId -f $CAMERA_FLAGS $NO_SLIDE -n $CAMERA_COMPONENT")
        } catch (error: Throwable) {
            plate?.remove()
            cameraLaunched = false
            cameraWasOnTop = false
            throw error
        }
        val ok = !out.contains("Error", ignoreCase = true)
        if (!ok) {
            plate?.remove()
            cameraLaunched = false
            cameraWasOnTop = false
            Log.w(TAG, "camera launch refused: ${out.take(200)}")
        }
        if (ok) {
            cameraHome = home
            cameraBackdrop = null
            if (home != null) {
                val source = home
                val density = geometry.dpi / 160f
                guardedThread("camera-backdrop") {
                    val blurred = runCatching { CameraBackdrop.blurred(source, density) }.getOrNull() ?: return@guardedThread
                    var keep = false
                    synchronized(cameraLock) {
                        if (cameraLaunched && cameraLaunchedAt == launchAt && cameraHome != null) {
                            cameraBackdrop = blurred
                            keep = true
                        }
                    }
                    if (!keep) runCatching { blurred.recycle() }
                }.start()
            }
            if (plate != null) revealCamera(plate, displayId, launchAt)
            // NO TAP BY THE LENSES ANY MORE (the owner, 2026-11-16): a swipe in from the right edge
            // closes it, and the pull from the bottom — the tap in the band beside the cameras was
            // the only way once, and now only closed it by accident. [watchBandTaps] is left for the
            // phone on which neither swipe reaches us, unused.
            // Its fingers read even with the panel asleep under it: the pulls close it (closeCameraFromBack).
            syncTouchWatch()
        }
        return ok
    }

    /**
     * Camera briefly reports HAS_DRAWN at the front screen's size with an empty
     * buffer. Keep the two preview marks until the actual rear window has drawn.
     * Give up promptly on a system prompt, a new drag or a failed launch.
     */
    private fun revealCamera(plate: GuestCover, displayId: Int, launch: Long) {
        runCatching {
            guarded {
                try {
                    fun valid() = !dozing && !panelAod && !pocketed && cameraLaunched &&
                        cameraLaunchedAt == launch && cameraReturning.get() != launch
                    val until = android.os.SystemClock.uptimeMillis() + 1_350L
                    val rear = geometry
                    var readyAt = 0L
                    while (valid() && android.os.SystemClock.uptimeMillis() < until) {
                        val dump = exec("dumpsys window displays | grep -E 'mDisplayId=|mFocusedApp='")
                        val top = FocusDump.focusedPackage(dump, displayId)
                        if (top != null && top != CAMERA_PACKAGE && top != PKG) return@guarded
                        val task = FocusDump.focusedTask(dump, displayId)
                        val correctSize = top == CAMERA_PACKAGE && task != null && GuestDrawn.drawn(
                            exec("dumpsys window $CAMERA_PACKAGE"), task, displayId, rear.widthPx, rear.heightPx,
                            exactSize = true,
                        )
                        if (correctSize) {
                            if (cameraLaunchedAt == launch) cameraWasOnTop = true
                            val now = android.os.SystemClock.uptimeMillis()
                            if (readyAt == 0L) readyAt = now
                            if (now - readyAt >= 180L) break
                        } else readyAt = 0L
                        Thread.sleep(30L)
                    }
                    val start = android.os.SystemClock.uptimeMillis()
                    CameraFrameClock.animate { now, vsync ->
                        val t = ((now - start) / 100f).coerceAtLeast(0f)
                        if (t >= 1f || !valid()) false
                        else {
                            plate.place(0f, 1f - t, vsync)
                            true
                        }
                    }
                } finally {
                    plate.remove()
                }
            }.apply { name = "camera-opening"; isDaemon = true; start() }
        }.onFailure { plate.remove() }
    }

    /**
     * Closing the camera from the back: a tap in its empty grey band.
     *
     * The camera's rear-screen layout has no way out of its own, and nothing can be drawn
     * over it — HyperOS refuses windows on the rear display to apps outside a short
     * whitelist. So the tap is read from the rear touchscreen itself, which shell may read,
     * for as long as the camera we opened is up (see [BandTap]); the camera ignores taps
     * there. The answer is Back to the rear display, the camera's own exit, which takes its
     * front-screen half with it and finishes a recording properly — sent only while the
     * camera has focus there, so it never reaches anything else.
     */
    @Volatile private var bandTaps: Process? = null

    @Suppress("unused")
    private fun watchBandTaps(displayId: Int) {
        stopBandTaps()
        val device = BandTap.rearDevice(exec("getevent -pl"))
        if (device == null) {
            Log.w(TAG, "camera close: no rear touchscreen in getevent — the camera closes from the front only")
            return
        }
        val (path, maxX, maxY) = device
        // The zone is the display's own left inset, the lens column, as the system reports
        // it for this model (RearGeometry); the 17 Pro's when it does not say.
        val band = BandTap.band(geometry)
        val proc = try {
            ProcessBuilder("sh", "-c", "exec getevent $path").redirectErrorStream(true).start()
        } catch (e: Exception) {
            Log.w(TAG, "camera close: getevent failed: ${e.message}")
            return
        }
        bandTaps = proc
        val since = android.os.SystemClock.elapsedRealtime()
        Log.i(TAG, "camera close: watching $path for a tap in the left ${"%.1f".format(band * 100)}%")
        guarded {
            val tap = BandTap(maxX, maxY, band)
            try {
                proc.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - since > BAND_WATCH_MS) break
                        // NOT OVER AFTER ONE TAP. A Back may only take down something inside
                        // the camera — its pocket warning, a recording it stops first — and
                        // the camera stays; the watch used to end there, and every tap after
                        // it went nowhere. It ends when the panel is back in front.
                        if (tap.feed(line, now) && !sendCameraBack(displayId)) break
                    }
                }
            } catch (_: Exception) {
            } finally {
                if (bandTaps === proc) stopBandTaps()
            }
        }.apply { isDaemon = true; name = "camera-band-taps"; start() }
        // getevent blocks while nobody touches the screen, so the time limit needs its own clock.
        guarded {
            try { Thread.sleep(BAND_WATCH_MS) } catch (_: InterruptedException) { return@guarded }
            if (bandTaps === proc) stopBandTaps()
        }.apply { isDaemon = true; name = "camera-band-taps-limit"; start() }
    }

    /**
     * The camera we opened closed from the back by a pull or a swipe: Back to it, and its task gone
     * if Back is not enough ([sendCameraBack], the band tap's own way). Off the touch reader.
     */
    private val cameraReturning = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile private var cameraDrag: CameraEdgeDrag? = null
    /** The drag whose cover was warmed at touch-down, so its release does not drop it. */
    @Volatile private var cameraWarmDrag: CameraEdgeDrag? = null

    /** A cover captured on touch-down, waiting for the drag to cross the slop. */
    private val cameraWarmLock = Any()
    private var cameraWarm: CameraReturn? = null
    private var cameraWarmLaunch = 0L
    private var cameraWarmDisplay = -1
    private var cameraWarmThread: Thread? = null

    private fun cameraEdgeTouch(e: RearTouches.Event, onEdge: Boolean): Boolean {
        if (e is RearTouches.Down) {
            cameraDrag?.cancel()
            cameraDrag = null
            cameraWarmDrag = null
            dropCameraWarm()
            val allowed = onEdge && !sheetUp && !notices.isUp && !panelControlCenter &&
                guest?.onTop != true && cameraUp() && !pocketed
            cameraDrag = if (allowed) CameraEdgeDrag(e) else null
            if (cameraDrag != null) warmCameraClose(rearDisplay())
            return cameraDrag != null
        }
        val drag = cameraDrag ?: return false
        if (drag.feed(e)) {
            cameraWarmDrag = drag
            closeCameraFromBack("right edge drag", drag)
        }
        if (e is RearTouches.Up) {
            cameraDrag = null
            if (cameraWarmDrag === drag) cameraWarmDrag = null else dropCameraWarm()
        }
        // Consume even a cancelled edge contact. EdgeGestures would otherwise
        // translate the same short pull into an unconditional Back on release.
        return true
    }

    /**
     * A finger landing on the right edge while the camera is up may become the close drag.
     * Capture the camera's last frame and the blurred backdrop now, off the touch reader, so
     * the drag shows the cover on its first frame instead of after a capture.
     */
    private fun warmCameraClose(displayId: Int) {
        val launch = cameraLaunchedAt
        if (launch == 0L || !cameraLaunched || !cameraWasOnTop || !cameraUp()) return
        synchronized(cameraWarmLock) {
            if (cameraWarmLaunch == launch && cameraWarmDisplay == displayId) return
            dropCameraWarmLocked()
            cameraWarmLaunch = launch
            cameraWarmDisplay = displayId
            val blurred = cameraBackdrop
            val home = cameraHome
            val stack = coverStack
            val rear = geometry
            val thread = guardedThread("camera-cover") {
                val cover = runCatching {
                    val freshBlur = if (blurred == null) home?.let { CameraBackdrop.blurred(it, rear.dpi / 160f) } else null
                    try {
                        CameraReturn.capture(stack, rear, displayId, blurred ?: freshBlur)
                    } finally {
                        freshBlur?.recycle()
                    }
                }.onFailure { Log.w(TAG, "camera return: no preview", it) }.getOrNull()
                var keep = false
                synchronized(cameraWarmLock) {
                    if (cameraWarmThread === Thread.currentThread()) {
                        cameraWarmThread = null
                        if (cameraWarmLaunch == launch && cameraWarmDisplay == displayId &&
                            cameraLaunched && cameraLaunchedAt == launch
                        ) {
                            cameraWarm = cover
                            keep = cover != null
                        }
                    }
                }
                if (!keep) cover?.close()
            }
            cameraWarmThread = thread
            thread.start()
        }
    }

    private fun dropCameraWarmLocked() {
        cameraWarmLaunch = 0L
        cameraWarmDisplay = -1
        cameraWarmThread = null
        val old = cameraWarm
        cameraWarm = null
        old?.let { runCatching { it.close() } }
    }

    private fun dropCameraWarm() = synchronized(cameraWarmLock) { dropCameraWarmLocked() }

    /** The cover warmed at touch-down for this launch, waiting for it if the capture is still in flight. */
    private fun takeCameraWarm(launch: Long, displayId: Int): CameraReturn? {
        var thread: Thread? = null
        synchronized(cameraWarmLock) {
            if (cameraWarmLaunch != launch || cameraWarmDisplay != displayId) return null
            thread = cameraWarmThread
        }
        thread?.let { runCatching { it.join(400L) } }
        synchronized(cameraWarmLock) {
            if (cameraWarmLaunch != launch || cameraWarmDisplay != displayId) return null
            val pending = cameraWarmThread
            if (pending != null && pending.isAlive) {
                // Still capturing after the wait: the drag captures for itself instead.
                dropCameraWarmLocked()
                return null
            }
            val result = cameraWarm
            cameraWarm = null
            cameraWarmLaunch = 0L
            cameraWarmDisplay = -1
            cameraWarmThread = null
            return result
        }
    }

    private fun closeCameraFromBack(why: String, drag: CameraEdgeDrag? = null) {
        val launch = cameraLaunchedAt
        if (launch == 0L) {
            if (drag != null) dropCameraWarm()
            return
        }
        if (!cameraReturning.compareAndSet(0L, launch)) {
            // A return for an older launch still finishing must not swallow closing the new one.
            val prev = cameraReturning.get()
            if (prev == launch || !cameraReturning.compareAndSet(prev, launch)) {
                if (drag != null) dropCameraWarm()
                return
            }
        }
        Log.i(TAG, "camera close: $why")
        runCatching {
            guarded {
                try {
                    if (cameraUp() && launch == cameraLaunchedAt) sendCameraBack(rearDisplay(), animate = true, drag = drag)
                } finally {
                    cameraReturning.compareAndSet(launch, 0L)
                }
            }.apply { isDaemon = true; name = "camera-return"; start() }
        }.onFailure { cameraReturning.compareAndSet(launch, 0L) }
    }

    private fun stopBandTaps() {
        bandTaps?.let { runCatching { it.destroy() } }
        bandTaps = null
    }

    /**
     * A tap in the zone: Back to the camera if it has the rear display's focus. False when
     * the watch is over — the panel has the focus again, so the camera is gone. Anything
     * else in focus, a system warning say, gets no Back and the watch goes on.
     */
    private fun sendCameraBack(displayId: Int, animate: Boolean = false, drag: CameraEdgeDrag? = null): Boolean {
        val backLaunch = cameraLaunchedAt
        fun valid() = !dozing && cameraLaunchedAt == backLaunch && !panelAod && !pocketed
        val warm = if (animate) takeCameraWarm(backLaunch, displayId) else null
        var transition: CameraReturn? = warm
        try {
            var focused: String? = null
            var backTask: Int? = null
            // A camera already seen in front of the panel needs no look before the drag starts:
            // the cover follows the finger from the first frame, and the focus and task are
            // read again right before the panel is raised (stillCamera). A camera not yet known
            // to be up is looked at first, and waited for if it is still starting.
            val knownUp = animate && drag != null && cameraLaunched && cameraWasOnTop && valid()
            if (!knownUp) {
                val before = exec("dumpsys window displays | grep -E 'mDisplayId=|mFocusedApp='")
                focused = FocusDump.focusedPackage(before, displayId)
                // The camera this Back is for: its task, and which opening of it this is.
                backTask = FocusDump.focusedTask(before, displayId)
                // A close during the launch: the panel still has the rear's focus for a moment
                // after `am start`, until the camera takes it. Wait for the camera before taking
                // the panel for the camera already closed (CameraLaunchWait).
                if (focused == PKG && cameraLaunched && !cameraWasOnTop && valid()) {
                    val awaited = CameraLaunchWait.await(
                        displayId = displayId,
                        focused = focused,
                        task = backTask,
                        panelPkg = PKG,
                        cameraPkg = CAMERA_PACKAGE,
                        waitable = true,
                        valid = ::valid,
                        now = { android.os.SystemClock.uptimeMillis() },
                        sleep = { Thread.sleep(it) },
                        dump = { exec("dumpsys window displays | grep -E 'mDisplayId=|mFocusedApp='") },
                    )
                    focused = awaited.pkg
                    backTask = awaited.task
                    if (awaited.waited) {
                        Log.i(TAG, "camera close: display $displayId had the panel in focus while the camera was starting" +
                            if (focused == CAMERA_PACKAGE) " — the camera took it" else " — it never took it")
                    }
                    val task = backTask
                    if (focused == CAMERA_PACKAGE && task != null) {
                        // The camera has taken the rear; wait for its preview to draw so the cover
                        // is the preview, not the panel it is replacing (bounded; what is there
                        // after the wait is captured anyway).
                        val until = android.os.SystemClock.uptimeMillis() + CAMERA_DRAW_WAIT_MS
                        while (valid() && android.os.SystemClock.uptimeMillis() < until) {
                            val drawn = GuestDrawn.drawn(
                                exec("dumpsys window $CAMERA_PACKAGE"), task, displayId,
                                geometry.widthPx, geometry.heightPx, exactSize = true,
                            )
                            if (drawn) break
                            Thread.sleep(30L)
                        }
                    }
                }
                if (focused != CAMERA_PACKAGE) {
                    val over = focused == PKG
                    Log.i(TAG, "camera close: display $displayId has $focused in focus, not the camera — no Back" +
                        if (over) "; the panel is back, the watch ends" else "; still watching")
                    // The camera is over: released if it was seen up, else only forgotten — either
                    // way the back is no longer the camera's (cameraUp).
                    if (over) {
                        if (cameraWasOnTop) closeCamera(backLaunch)
                        else if (valid()) synchronized(cameraLock) {
                            if (cameraLaunchedAt == backLaunch) {
                                cameraLaunched = false
                                cameraWasOnTop = false
                                cameraHome = null
                                cameraBackdrop = null
                            }
                        } else return true
                    }
                    return !over
                }
                if (focused == CAMERA_PACKAGE) cameraWasOnTop = true
            }
            if (animate && (!valid() || !cameraLaunched)) return false
            val cameraTask = java.util.concurrent.atomic.AtomicInteger(backTask ?: -1)
            if (animate && transition == null) {
                val captureAt = android.os.SystemClock.uptimeMillis()
                transition = runCatching {
                    val cached = cameraBackdrop
                    val freshBlur = if (cached == null) cameraHome?.let { CameraBackdrop.blurred(it, geometry.dpi / 160f) } else null
                    try {
                        CameraReturn.capture(coverStack, geometry, displayId, cached ?: freshBlur)
                    } finally {
                        freshBlur?.recycle()
                    }
                }.onFailure { Log.w(TAG, "camera return: no preview", it) }.getOrNull()
                if (transition != null) Log.i(TAG, "camera close: preview cover ready in ${android.os.SystemClock.uptimeMillis() - captureAt} ms")
            }
            // A drag can span a focus change. Verify the camera immediately before Back.
            fun stillCamera(): Boolean {
                if (!cameraLaunched || !valid()) return false
                val roots = TaskRead.roots(displayId)
                if (roots != null && roots.any { it.focused != null }) {
                    val focused = roots.firstOrNull { it.focused == true } ?: return false
                    if (focused.topPackage != CAMERA_PACKAGE) return false
                    cameraTask.set(focused.taskId)
                    return true
                }
                val latest = exec("dumpsys window displays | grep -E 'mDisplayId=|mFocusedApp='")
                if (FocusDump.focusedPackage(latest, displayId) != CAMERA_PACKAGE) return false
                FocusDump.focusedTask(latest, displayId)?.let { cameraTask.set(it) }
                return true
            }
            val cover = transition
            if (cover == null) {
                if (drag != null) {
                    val timeout = android.os.SystemClock.uptimeMillis() + 12_000L
                    while (!drag.released && cameraLaunched && valid() && android.os.SystemClock.uptimeMillis() < timeout) {
                        Thread.sleep(12L)
                    }
                    if (!drag.released || !drag.close) return true
                }
                if (animate && !stillCamera()) return false
                sendBackToFocusedCamera(displayId, cameraTask.get().takeIf { it > 0 }, backLaunch)
                return true
            }
            val focusChanged = java.util.concurrent.atomic.AtomicBoolean()
            val cameraTaskHidden = java.util.concurrent.atomic.AtomicBoolean()
            val committed = cover.animateReturn(
                drag,
                valid = { valid() && !focusChanged.get() },
                stillTracking = { cameraLaunched && (cameraDrag == null || cameraDrag === drag) },
                panelLive = { cameraTaskHidden.get() },
            ) {
                guarded {
                    synchronized(cameraLock) {
                        val t0 = android.os.SystemClock.uptimeMillis()
                        if (!stillCamera()) {
                            focusChanged.set(true)
                            return@guarded
                        }
                        val t1 = android.os.SystemClock.uptimeMillis()
                        val task = cameraTask.get().takeIf { it > 0 }
                        val panelTask = taskId()
                        val t2 = android.os.SystemClock.uptimeMillis()
                        if (panelTask <= 0) {
                            sendBackToFocusedCamera(displayId, task, backLaunch, settleMs = CAMERA_PREVIEW_BACK_MS)
                            return@guarded
                        }
                        // Restore the existing panel without a second system slide.
                        // Once the panel leads the rear stack, the camera watcher can
                        // release the now hidden camera task.
                        cameraWasOnTop = true
                        val raisedAt = android.os.SystemClock.uptimeMillis()
                        if (task != null && TaskShaper.returnFromCamera(panelTask, task)) {
                            val t3 = android.os.SystemClock.uptimeMillis()
                            hiddenCameraTask = task
                            // The panel draws as soon as it is back in front. Its focus is no
                            // guide here: the rear's mFocusedApp can lag until a touch or key
                            // moves the display's input focus, while the panel is already up.
                            // The panel itself says when it has drawn (IRearService.panelDrawn);
                            // the window dump is only the fallback when that word does not come.
                            val deadline = t3 + CAMERA_PANEL_RAISE_MS
                            var fallbackAt = t3 + 70L
                            while (valid() && android.os.SystemClock.uptimeMillis() < deadline) {
                                val now = android.os.SystemClock.uptimeMillis()
                                val drawn = panelDrawnAt >= raisedAt ||
                                    (now >= fallbackAt && drawnOn(PKG, panelTask, displayId))
                                if (drawn) {
                                    val t4 = android.os.SystemClock.uptimeMillis()
                                    cameraTaskHidden.set(true)
                                    Log.i(TAG, "camera close: live panel raised and camera task hidden" +
                                        " (still ${t1 - t0} ms, task ${t2 - t1} ms, raise ${t3 - t2} ms, drawn ${t4 - t3} ms)")
                                    return@guarded
                                }
                                if (now >= fallbackAt) fallbackAt = now + 70L
                                Thread.sleep(6L)
                            }
                        }
                        if (stillCamera()) {
                            sendBackToFocusedCamera(displayId, cameraTask.get().takeIf { it > 0 }, backLaunch, settleMs = CAMERA_PREVIEW_BACK_MS)
                        }
                    }
                }.apply { name = "camera-back"; isDaemon = true; start() }
            }
            if (!committed) return true
            val deadline = android.os.SystemClock.uptimeMillis() + 2_100L
            var homeVisibleAt = 0L
            // HyperOS starts its own task-close animation as focus goes to the panel.
            // Keep the blurred home in front until that animation has cleared the rear.
            while (valid() && !focusChanged.get() && android.os.SystemClock.uptimeMillis() < deadline) {
                if (cameraTaskHidden.get()) {
                    // The panel is already up and drawn under the cover: bring it in now.
                    cover.revealLiveHome(::valid)
                    break
                }
                val dump = exec("dumpsys window displays | grep -E 'mDisplayId=|mFocusedApp='")
                val top = FocusDump.focusedPackage(dump, displayId)
                val now = android.os.SystemClock.uptimeMillis()
                if (top == PKG) {
                    if (homeVisibleAt == 0L) homeVisibleAt = now
                    val liveTask = FocusDump.focusedTask(dump, displayId) ?: taskId()
                    if (now - homeVisibleAt >= CAMERA_NATIVE_CLOSE_MS && drawnOn(PKG, liveTask, displayId)) {
                        cover.revealLiveHome(::valid)
                        break
                    }
                } else {
                    homeVisibleAt = 0L
                    if (top != null && top != CAMERA_PACKAGE) break
                }
                Thread.sleep(48L)
            }
            return true
        } finally {
            transition?.close()
        }
    }

    private fun sendBackToFocusedCamera(
        displayId: Int, backTask: Int?, backLaunch: Long, settleMs: Long = BACK_SETTLE_MS,
    ) {
        Log.i(TAG, "camera close: Back to display $displayId")
        exec("input -d $displayId keyevent KEYCODE_BACK")
        // Seen in front, so the panel coming back next releases its process — see below.
        if (cameraLaunched) cameraWasOnTop = true
        // AND IF BACK WAS NOT ENOUGH, THE TASK GOES. The camera decides what Back does: its
        // pocket warning takes it, so does a recording it stops first, and something it
        // shows that we cannot see might take every one. A tap here means "close the
        // camera", so if it still has the display a moment later its task is removed —
        // the same as swiping it away in recents: the activity is paused, stopped and
        // destroyed, a recording finishes the way it does when Home is pressed, and the
        // front-screen half goes with it (measured: both tasks gone, the panel in focus).
        guarded {
            try { Thread.sleep(settleMs) } catch (_: InterruptedException) { return@guarded }
            val dump = exec("dumpsys window displays | grep -E 'mDisplayId=|mFocusedApp='")
            if (FocusDump.focusedPackage(dump, displayId) != CAMERA_PACKAGE) return@guarded
            val task = FocusDump.focusedTask(dump, displayId) ?: return@guarded
            // ONLY THE CAMERA THE BACK WAS SENT TO. Closed and opened again inside this wait,
            // the camera in focus is the NEW one, and it was removed a fraction of a second
            // after it opened — "next time I enter it, it dismisses itself after half a second
            // or less" (the owner, 2026-11-16; measured: Back 02:41:41.650, opened again
            // 42.547, "still up after Back — removing its task" 42.666).
            if (task != backTask || cameraLaunchedAt != backLaunch) {
                Log.i(TAG, "camera close: the camera in focus is not the one Back was sent to (opened again) — left alone")
                return@guarded
            }
            Log.i(TAG, "camera close: still up after Back — removing its task $task")
            exec("am stack remove $task")
        }.apply { isDaemon = true; name = "camera-close-settle"; start() }
    }

    /**
     * The camera we started, and whether we have yet seen it in front of the panel.
     *
     * NOTHING EVER CLOSED IT. The camera was launched onto the rear display and left
     * there: dismissing it takes its UI away and hands the display back, but the process
     * stays resident with its task still stacked under the panel. The hardware is
     * released — the camera service logs the DISCONNECT — so this is not a sensor left
     * running, but it is an application kept alive for nothing and a task that can be
     * resumed by accident.
     *
     * The pair of flags is what makes closing it safe. Seeing the panel on top is not on
     * its own evidence the camera is finished with; the panel is on top for the whole
     * time before the camera has come up too. Only a panel that is on top AFTER the
     * camera was seen in front of it means the user has closed it.
     */
    @Volatile private var cameraLaunched = false
    @Volatile private var cameraWasOnTop = false
    /**
     * When [cameraLaunched] was set (elapsedRealtime ms: the camera's clocks run on through
     * deep sleep, which uptime does not): a launch never seen in front is forgotten after
     * [CAMERA_UNSEEN_MS].
     */
    @Volatile private var cameraLaunchedAt = 0L

    /**
     * The panel in front, and the camera we launched never seen ahead of it for
     * [CAMERA_UNSEEN_MS]: opened and closed between two ticks, or closed by the strip's own
     * Back. The flags would otherwise hold [cameraUp] — no sheet — forever.
     *
     * NOT SEEN IS NOT GONE. Opened and Backed out of inside one tick (1.3 s, seen
     * 2026-10-30: Xiaomi's edge Back, which the camera answers by moving its own task back)
     * left both its tasks alive — the front-screen half waiting on the front the next time
     * the phone was turned over — and this only forgot it. So a camera with tasks still
     * stacked is closed as a seen one is (closeCamera); with none, there is nothing to do.
     */
    /**
     * The camera we opened has the rear display's focus now: in front of the panel because we put it there.
     *
     * A camera in front with no launch of ours on record is a stray — a close that raced the
     * launch forgot it, or this service was restarted behind it. It is adopted rather than
     * re-placed over: re-placing cannot move a task already on the rear, and the camera stayed
     * in front with nothing watching it and no way to close it. Adopted, it is closed like any
     * camera we launched: the right-edge drag, Back, and the keep-alive's own release.
     */
    private fun cameraInFront(displayId: Int): Boolean {
        val top = FocusDump.focusedPackage(exec("dumpsys window displays | grep -E 'mDisplayId=|mFocusedApp='"), displayId)
        if (cameraLaunched) return top in CAMERA_FRONTS
        if (top != CAMERA_PACKAGE) return false
        synchronized(cameraLock) {
            if (cameraLaunched) return true
            cameraLaunched = true
            cameraWasOnTop = true
            cameraLaunchedAt = android.os.SystemClock.elapsedRealtime()
            cameraHome = null
            cameraBackdrop = null
            hiddenCameraTask = -1
        }
        dropCameraWarm()
        Log.i(TAG, "camera: in front of the panel with no launch on record — adopted, so the back can close it")
        adoptPlaced(displayId, "the camera is in front")
        syncTouchWatch()
        return true
    }

    /**
     * What is in front of the panel because the camera is: the camera, and the gallery it opens
     * by itself for the picture just taken (measured 2026-11-16: ExternalPhotoPageActivity started
     * by the camera three seconds after it opened, and the keep-alive re-placed the panel over it).
     */
    private val CAMERA_FRONTS = setOf(CAMERA_PACKAGE, "com.miui.gallery")

    private fun forgetUnseenCamera(launch: Long = cameraLaunchedAt) {
        if (!cameraLaunched || cameraWasOnTop) return
        if (cameraLaunchedAt != launch) return
        if (android.os.SystemClock.elapsedRealtime() - cameraLaunchedAt < CAMERA_UNSEEN_MS) return
        if (StackList.taskIdsOf(exec("am stack list"), CAMERA_PACKAGE).isNotEmpty()) {
            Log.i(TAG, "camera: never seen in front, but its tasks are still there — closing it")
            closeCamera(launch)
            return
        }
        synchronized(cameraLock) {
            if (cameraLaunchedAt != launch) return
            Log.i(TAG, "camera: launched but never seen in front, and the panel is — forgotten")
            cameraLaunched = false
            cameraWasOnTop = false
            cameraHome = null
            cameraBackdrop = null
            stopBandTaps()
        }
        dropCameraWarm()
    }

    /**
     * The camera was closed on the back: both its halves go, then its process.
     *
     * THE FRONT HALF STAYED. The camera opened on the back brings up a companion on the
     * front screen (MainScreenSelfieActivity, a task of its own), and closing the camera on
     * the back does not always take it along: measured on OS4.0.5.0, when the camera leaves
     * the rear by moving its own task back rather than through our Back, the companion
     * stays focused on the front, and that kept the process foreground, so the `am kill`
     * below declined and the camera was waiting on the front the next time the phone was
     * turned over. Its tasks are removed first — the same as swiping them away in recents,
     * which ends a recording the way Home does (see sendCameraBack) — and with no task left
     * nothing is foreground any more.
     *
     * `am kill` rather than `am force-stop` after that, still: kill declines to touch a
     * process the system considers foreground, so a recording still being written out keeps
     * its process. Getting this wrong costs somebody their video; getting it too gently
     * costs one resident process until the next time.
     */
    private fun closeCamera(expectedLaunch: Long = cameraLaunchedAt) {
        synchronized(cameraLock) {
            if (cameraLaunchedAt != expectedLaunch) return
            stopBandTaps()
            cameraHome = null
            cameraBackdrop = null
            cameraLaunched = false
            cameraWasOnTop = false
            hiddenCameraTask = -1
            dropCameraWarm()
            val tasks = StackList.taskIdsOf(exec("am stack list"), CAMERA_PACKAGE)
            Log.i(TAG, "camera dismissed and the panel is back — removing its tasks $tasks and releasing it")
            for (task in tasks) exec("am stack remove $task")
            exec("am kill $CAMERA_PACKAGE")
        }
    }

    /**
     * Pulls a stranded panel back onto the rear display. See the AIDL doc for why this
     * cannot live inside show().
     *
     * Deliberately does nothing unless the panel is definitely on the MAIN display. An
     * unknown answer (panel asleep, layer not drawn, unparseable dump) must not move a
     * task: this runs every watchdog tick, and a check that acts on uncertainty would
     * shove a correctly-placed panel around the display topology every 20 seconds.
     *
     * DISPLACED is not this function's problem either, and that is not an oversight: the
     * task is already on the rear display, merely behind something, and moving a task to
     * the display it is already on does not raise it. That case needs a full placement —
     * see the keep-alive.
     */
    override fun ensureOnRear(displayId: Int): Boolean = synchronized(placing) {
        if (displayId < 0) return@synchronized false
        // Run on USER_PRESENT too: a guest hidden behind the keyguard is on the front now.
        unhideIfExposed("the front was unlocked")
        val where = panelWhere()
        if (where != Where.MAIN) {
            strandStrikes = 0
            if (where == Where.REAR) adoptPlaced(displayId, "ensureOnRear")
            return false
        }
        val task = taskId()
        if (task <= 0) return false
        strandStrikes++
        Log.w(TAG, "task $task compositing on the MAIN display (strike $strandStrikes) — moving it back")
        // A recovery like any other (see [place]): the lock is what hoists the panel onto the
        // front, and the back went dark with that lock — moved back, it stays dark.
        val lightIt = PlaceLight.wake(false, rearLit(displayId), dozing)
        moveToDisplay(task, displayId)
        if (lightIt) wake(displayId)
        adoptPlaced(displayId, "ensureOnRear")

        // Last resort. If repeated moves will not get it off the main display, the
        // panel is sitting on top of whatever the user is actually doing, and no
        // amount of patience improves that. Tearing it down is the lesser harm — the
        // keep-alive re-places it afterwards, and a panel that flickers is better than
        // one parked over the foreground app.
        if (strandStrikes >= MAX_STRAND_STRIKES) {
            Log.e(TAG, "still on the main display after $strandStrikes moves — removing task")
            strandStrikes = 0
            exec("am stack remove $task")
            placedDisplayId = -1
            syncTouchWatch()
        }
        return true
    }

    /**
     * Whether SurfaceFlinger is actually COMPOSITING RearActivity on the rear panel —
     * see [SurfaceDump] for why composition is the signal, and what each answer means.
     */
    private fun panelWhere(): Where {
        val rear = rearPhysicalId()
        return SurfaceDump.where(exec("dumpsys SurfaceFlinger"), PKG) { id ->
            if (rear != null) id == rear else id.endsWith(REAR_PHYSICAL_ID_SUFFIX)
        }
    }

    /**
     * The rear display as it really is (RearGeometry): its size, lens column, corner and
     * density, the one source the shell takes any of them from. Read the first time anything
     * needs it and kept — it belongs to the panel, so it never changes: display 1 as the
     * window manager has it first (the frame task bounds and layers are in), `dumpsys
     * display`'s device line for what that does not say and for the density (the Display's
     * is the override a guest may have set), the 17 Pro's for the rest. Logged with what
     * each said, so a Pro Max's first run says what it read. Kept only once a source has said
     * its size (RearGeometry.known): with neither read, the 17 Pro's stands in and the rear is
     * asked again after [GEOMETRY_RETRY_MS] — the frame and the strip, made once, keep the
     * geometry they were made with.
     */
    private val geometry: RearGeometry
        get() {
            knownGeometry?.let { return it }
            val now = android.os.SystemClock.uptimeMillis()
            fallbackGeometry?.takeIf { now < geometryRetryAt }?.let { return it }
            synchronized(geometryLock) {
                knownGeometry?.let { return it }
                fallbackGeometry?.takeIf { now < geometryRetryAt }?.let { return it }
                val display = runCatching {
                    context?.getSystemService(android.hardware.display.DisplayManager::class.java)
                        ?.getDisplay(Panel.DISPLAY_ID)?.let(RearGeometry::reading)
                }.onFailure { Log.w(TAG, "rear geometry: display ${Panel.DISPLAY_ID} unreadable: ${it.message}") }.getOrNull()
                val dump = runCatching {
                    rearPhysicalId()?.let { DisplayDump.device(exec("dumpsys display | grep 'DisplayDeviceInfo'"), it) }
                }.getOrNull()
                val g = RearGeometry.resolve(display, dump)
                val known = RearGeometry.known(display, dump)
                if (known || fallbackGeometry == null) {
                    Log.i(TAG, "rear geometry: ${g.widthPx}x${g.heightPx}, lenses to x ${g.cutoutPx}, corner ${g.cornerPx}, " +
                        "${g.dpi} dpi (fit ${"%.4f".format(g.fitX)} x ${"%.4f".format(g.fitY)}) — display said $display, dumpsys $dump" +
                        if (known) "" else " — neither said its size: the 17 Pro's for now, asked again later")
                }
                if (known) knownGeometry = g
                else { fallbackGeometry = g; geometryRetryAt = now + GEOMETRY_RETRY_MS }
                return g
            }
        }
    @Volatile private var knownGeometry: RearGeometry? = null
    /** The 17 Pro's stand-in while neither source says the rear's size, until [geometryRetryAt]. */
    @Volatile private var fallbackGeometry: RearGeometry? = null
    @Volatile private var geometryRetryAt = 0L
    private val geometryLock = Any()

    /** The rear display's physical id, once read. It belongs to the panel, so it never changes. */
    @Volatile private var knownRearId: String? = null
    private var warnedNoRearId = false

    /**
     * The physical id SurfaceFlinger knows the rear display by, read from the system.
     *
     * It was a constant — the tail of the 17 Pro's rear panel id — and on a Pro Max,
     * whose rear display is another panel, nothing matched it: the panel on the back read
     * as on the MAIN display, every tick tried to move it to the display it was already
     * on, the system refused, and three refusals finished it as stranded. See [SurfaceDump].
     *
     * Null when `dumpsys display` does not say, and then [panelWhere] falls back to the
     * 17 Pro's suffix, which is what it always did. Asked again next time rather than
     * remembered as missing: a dump that came back empty once is not a phone without one.
     */
    private fun rearPhysicalId(): String? {
        knownRearId?.let { return it }
        val dump = exec("dumpsys display | grep -E 'mDisplayId=|mPrimaryDisplayDevice='")
        val id = DisplayDump.physicalId(dump, Panel.DISPLAY_ID)
        if (id != null) {
            Log.i(TAG, "rear display ${Panel.DISPLAY_ID} is physical display $id")
            knownRearId = id
        } else if (!warnedNoRearId) {
            warnedNoRearId = true
            Log.w(TAG, "no physical id for display ${Panel.DISPLAY_ID} in dumpsys display — matching the 17 Pro's")
        }
        return id
    }

    private fun pollTaskId(): Int {
        repeat(20) {
            val id = taskId()
            if (id > 0) return id
            Thread.sleep(50)
        }
        return -1
    }

    private fun taskId(): Int {
        val viaTasks = TaskRead.panelTask(PKG)
        if (viaTasks > 0) return viaTasks
        return StackList.parseTaskId(exec("am stack list"), PKG, OwnPanel.ACTIVITY)
    }

    /**
     * The other build's panel (release vs dev, see [OwnPanel]) is on top of [displayId]: the
     * back is that install's. Logged on the change only — a recovery asks every tick.
     */
    private fun otherBuildOnTop(displayId: Int): Boolean {
        val other = StackList.otherBuildOnTop(exec("am stack list"), PKG, displayId)
        if (other != otherBuildSeen) {
            otherBuildSeen = other
            Log.i(TAG, if (other) "the other build's panel has display $displayId — standing down until asked"
                else "the other build's panel no longer has display $displayId")
        }
        return other
    }
    @Volatile private var otherBuildSeen = false

    /** Single-quote for `sh -c`, escaping embedded single quotes. */
    private fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /**
     * The facts a bug report about the rear display needs, from the shell: the firmware,
     * every package that could own the rear screen and its state, the launcher
     * components registered for it, the rear-display settings, and what the window and
     * power managers say about display 1. Bounded by `head` everywhere; it is pasted
     * into a chat, not a file.
     */
    override fun rearReport(): String = exec(REPORT)

    override fun rearBrightness(): Int =
        exec("settings get system sub_display_screen_brightness").trim().toIntOrNull() ?: -1

    override fun rearAutoBrightness(): Boolean =
        exec("settings get secure sub_display_screen_brightness_mode").trim() == "1"

    override fun setRearAutoBrightness(on: Boolean) {
        exec("settings put secure sub_display_screen_brightness_mode ${if (on) 1 else 0}")
    }

    override fun quickStates(): String {
        val bt = exec("settings get global bluetooth_on").trim().let { it != "0" && it.isNotEmpty() && it != "null" }
        val wifi = exec("settings get global wifi_on").trim().let { it != "0" && it.isNotEmpty() && it != "null" }
        // Single and multi-SIM settings: mobile_data or mobile_data0/mobile_data1.
        val data = exec("settings list global | grep -E '^mobile_data[0-9]*=1' | head -1").isNotBlank()
        fun b(v: Boolean) = if (v) "1" else "0"
        return "${b(bt)},${b(data)},${b(wifi)}"
    }

    /**
     * The App Portal's guest: the app we put on the rear, its task, whether it was last on
     * top. Null when there is none. Replaced whole under [placing]; only [Guest.onTop] is
     * changed off the lock, and only by compare-and-set against the guest it was read
     * from, so a reading that predates a launch can never write the old guest back.
     * [Guest.placed] is false until [guestPlaced]: while a launch waits to see whether the
     * task survives its move, the keep-alive leaves it and its frame alone.
     * [Guest.landed]: a launch has moved it onto the rear — from then on it is the sheet's
     * guest, buttons and slider ([Guest.sheetOnTop], PortalAction.sheetGuest), without waiting
     * the two seconds for [Guest.placed].
     * [Guest.hiddenOnFront]: the sheet's Panel moved it to display 0 behind the keyguard
     * (see [onSheetButton]); it is still the guest, behind, and Resume brings it back.
     * [privateDisplay]: the display it is on when it is kept right of the cameras
     * (PrivateDisplay), -1 when on the rear itself. [onTop] is then our own word: the layer that
     * shows it up or not ([syncPrivate]), the panel under it on the rear all along.
     */
    private data class Guest(
        val pkg: String, val task: Int, val onTop: Boolean, val placed: Boolean = false,
        val hiddenOnFront: Boolean = false, val landed: Boolean = false,
        val privateDisplay: Int = -1,
        /** On that display only for this open, having closed itself behind the lock (LockRetry); the config says otherwise. */
        val lockRetried: Boolean = false,
        /** That display over the whole rear (PrivateDisplay.open: the keyboard), not right of the cameras. */
        val wide: Boolean = false,
    ) {
        val onPrivate: Boolean get() = privateDisplay >= 0

        /** Right of the cameras, on a display of its own: the frame round it and the camera strip beside it. */
        val keptRight: Boolean get() = onPrivate && !wide

        /** As the sheet shows it: null none, true on top (Panel), false behind (Resume). */
        val sheetOnTop: Boolean? get() = PortalAction.sheetGuest(landed, placed, onTop)
    }
    private val guestRef = AtomicReference<Guest?>(null)
    private var guest: Guest?
        get() = guestRef.get()
        set(value) {
            guestRef.set(value)
            syncGuestHold()
            syncNoRestrict()
            syncPrivate()
        }
    /** The Back bump and recent-apps opener over a guest on a private display, whose own Xiaomi cannot show (BackChevron). */
    private val backChevron by lazy {
        BackChevron(
            rearLayerStack(),
            geometry,
            apps = { portalApps },
            onLaunch = { pkg -> launchGuest(pkg, rearDisplay()) },
            onPin = { pkg, pinned -> pinPortalApp(pkg, pinned) },
            onFront = { sidebarAction() },
            onHaptic = ::shellHaptic,
        )
    }

    /** The sidebar's Send to front button: once the sidebar has closed, act as the sheet's Front button would. */
    private fun sidebarAction() {
        Thread({
            try { Thread.sleep(SIDEBAR_ACTION_DELAY_MS) } catch (_: InterruptedException) { return@Thread }
            val g = synchronized(placing) { guest?.takeIf { it.onTop } } ?: return@Thread
            if (guest?.let { it.task == g.task && it.onTop } != true) return@Thread
            onSheetButton(1, true)
        }, "sidebar-action").apply { isDaemon = true; start() }
    }
    /** The camera strip beside a guest on a private display (CameraStrip), showing the curved volume bar in the guest's edge colour. */
    private val strip by lazy {
        CameraStrip(
            rearLayerStack(),
            geometry,
            keyboard = { keyboardTop() },
            volume = { readMediaVolumeFraction() },
        ) { stripColor() }
    }

    private val audioManager by lazy {
        runCatching { context?.getSystemService(android.media.AudioManager::class.java) }.getOrNull()
    }

    /** Direct binder handle to system AudioService so volume reads/writes work as root/shell even when front screen is off & locked. */
    private val audioService by lazy {
        runCatching {
            val binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java)
                .invoke(null, "audio") as android.os.IBinder
            Class.forName("android.media.IAudioService\$Stub")
                .getMethod("asInterface", android.os.IBinder::class.java)
                .invoke(null, binder)
        }.getOrNull()
    }

    @Volatile private var audioMaxMethod: java.lang.reflect.Method? = null
    @Volatile private var audioVolumeMethod: java.lang.reflect.Method? = null

    private fun readMediaVolumeState(): Pair<Int, Int>? {
        runCatching {
            val svc = audioService
            if (svc != null) {
                val maxM = audioMaxMethod ?: runCatching {
                    svc.javaClass.getMethod("getStreamMaxVolume", Int::class.javaPrimitiveType)
                }.getOrNull()?.also { audioMaxMethod = it }
                val curM = audioVolumeMethod ?: runCatching {
                    svc.javaClass.getMethod("getStreamVolume", Int::class.javaPrimitiveType)
                }.getOrNull()?.also { audioVolumeMethod = it }
                if (maxM != null && curM != null) {
                    val max = maxM.invoke(svc, android.media.AudioManager.STREAM_MUSIC) as Int
                    if (max > 0) {
                        val cur = curM.invoke(svc, android.media.AudioManager.STREAM_MUSIC) as Int
                        return cur.coerceIn(0, max) to max
                    }
                }
            }
        }
        return runCatching {
            val am = audioManager ?: return null
            val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
            if (max <= 0) return null
            am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC).coerceIn(0, max) to max
        }.getOrNull()
    }

    @Volatile private var audioAppOpsEnsured = false

    private fun ensureAudioVolumeAppOps() {
        if (audioAppOpsEnsured) return
        audioAppOpsEnsured = true
        val myUid = android.os.Process.myUid()
        if (myUid > 0) execChecked("appops set --uid $myUid AUDIO_MEDIA_VOLUME allow")
        execChecked("appops set com.android.shell AUDIO_MEDIA_VOLUME allow")
        val appUid = context?.applicationInfo?.uid ?: 0
        if (appUid > 0) execChecked("appops set --uid $appUid AUDIO_MEDIA_VOLUME allow")
        execChecked("appops set $PKG AUDIO_MEDIA_VOLUME allow")
    }

    override fun pokeVolume() {
        strip.pokeVolume()
    }

    private fun readMediaVolumeFraction(): Float? =
        readMediaVolumeState()?.let { (cur, max) -> cur.toFloat() / max.toFloat() }

    private val volumeWorker by lazy {
        java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> guardedThread("rear-volume", r) }
    }
    private val queuedVolStep = java.util.concurrent.atomic.AtomicInteger(-1)

    private fun queueMediaVolumeStep(step: Int) {
        // A write arriving during the previous binder call must schedule its own drain.
        // Until that drain runs, further drag samples simply replace its target.
        if (queuedVolStep.getAndSet(step) == -1) {
            volumeWorker.execute {
                val target = queuedVolStep.getAndSet(-1)
                if (target >= 0) writeMediaVolumeStep(target)
            }
        }
    }

    private fun writeMediaVolumeStep(step: Int) {
        ensureAudioVolumeAppOps()
        val state = readMediaVolumeState() ?: return
        val oldStep = state.first
        val max = state.second
        val clamped = step.coerceIn(0, max)
        if (oldStep == clamped) return
        val callerPkg = if (android.os.Process.myUid() == 0) "android" else "com.android.shell"
        val svc = audioService
        if (svc != null) resolveAudioWriteMethods(svc)
        if (svc != null && oldStep == 0 && clamped > 0) {
            runCatching {
                audioAdj4?.invoke(svc, android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_UNMUTE, 0, callerPkg)
            }
        }
        val wroteViaBinder = runCatching {
            if (svc == null) return@runCatching false
            val m4 = audioSet4
            if (m4 != null) {
                m4.invoke(svc, android.media.AudioManager.STREAM_MUSIC, clamped, 0, callerPkg)
                return@runCatching true
            }
            val m5 = audioSet5
            if (m5 != null) {
                m5.invoke(svc, android.media.AudioManager.STREAM_MUSIC, clamped, 0, callerPkg, null)
                return@runCatching true
            }
            false
        }.getOrDefault(false)
        if (!wroteViaBinder || readMediaVolumeState()?.first != clamped) {
            runCatching {
                audioManager?.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, clamped, 0)
            }
        }
        if (svc != null && readMediaVolumeState()?.first != clamped) {
            // Fallback: step using adjustStreamVolume if setStreamVolume was filtered by AudioHardening.
            val dir = if (clamped > oldStep) android.media.AudioManager.ADJUST_RAISE else android.media.AudioManager.ADJUST_LOWER
            runCatching {
                val adj = audioAdj4
                if (adj != null) {
                    val delta = kotlin.math.abs(clamped - oldStep).coerceAtMost(max)
                    repeat(delta) {
                        adj.invoke(svc, android.media.AudioManager.STREAM_MUSIC, dir, 0, callerPkg)
                    }
                }
            }
        }
    }

    @Volatile private var audioWriteMethodsResolved = false
    @Volatile private var audioAdj4: java.lang.reflect.Method? = null
    @Volatile private var audioSet4: java.lang.reflect.Method? = null
    @Volatile private var audioSet5: java.lang.reflect.Method? = null

    private fun resolveAudioWriteMethods(svc: Any) {
        if (audioWriteMethodsResolved) return
        val methods = svc.javaClass.methods
        val int = Int::class.javaPrimitiveType
        val string = String::class.java
        audioAdj4 = methods.firstOrNull {
            it.name == "adjustStreamVolume" && it.parameterTypes.size == 4 &&
                it.parameterTypes[0] == int && it.parameterTypes[1] == int &&
                it.parameterTypes[2] == int && it.parameterTypes[3] == string
        }
        audioSet4 = methods.firstOrNull {
            it.name == "setStreamVolume" && it.parameterTypes.size == 4 &&
                it.parameterTypes[0] == int && it.parameterTypes[1] == int &&
                it.parameterTypes[2] == int && it.parameterTypes[3] == string
        }
        audioSet5 = methods.firstOrNull {
            it.name == "setStreamVolume" && it.parameterTypes.size == 5 &&
                it.parameterTypes[0] == int && it.parameterTypes[1] == int &&
                it.parameterTypes[2] == int && it.parameterTypes[3] == string &&
                it.parameterTypes[4] == string
        }
        audioWriteMethodsResolved = true
    }

    private var stripVolArmed = false
    private var stripVolDragging = false
    private var stripVolDownX = 0f
    private var stripVolDownY = 0f
    private var stripVolStartStep = 0
    private var stripVolMaxStep = 0
    private var stripVolLastStep = -1

    private fun cancelStripVolume() {
        if (stripVolDragging) strip.setVolumeDragging(false)
        stripVolArmed = false
        stripVolDragging = false
    }

    /** Drag in the camera space to adjust media volume. */
    private fun stripVolumeTouch(e: RearTouches.Event): Boolean {
        val active = placedDisplayId >= 0 && !panelAod && !dozing && !pocketed &&
            !sheetUp && !notices.isUp && !panelControlCenter && !controlCenter.isUp && !cameraUp()
        if (!active || e is RearTouches.Down) cancelStripVolume()
        if (!active) return false
        return when (e) {
            is RearTouches.Down -> {
                if (e.x < geometry.cutoutUnits) {
                    val state = readMediaVolumeState()
                    if (state != null) {
                        stripVolArmed = true
                        stripVolDragging = false
                        stripVolDownX = e.x
                        stripVolDownY = e.y
                        stripVolStartStep = state.first
                        stripVolMaxStep = state.second
                        stripVolLastStep = state.first
                        strip.setVolume(state.first.toFloat() / state.second.toFloat(), reveal = false)
                        true
                    } else false
                } else {
                    stripVolArmed = false
                    stripVolDragging = false
                    false
                }
            }
            is RearTouches.Move -> {
                if (!stripVolArmed) return false
                val dy = kotlin.math.abs(e.y - stripVolDownY)
                val dx = kotlin.math.abs(e.x - stripVolDownX)
                if (!stripVolDragging && dx > dy && dx >= CameraStripVolume.DRAG_SLOP_UNITS) {
                    cancelStripVolume()
                    return false
                }
                if (!stripVolDragging && dy >= CameraStripVolume.DRAG_SLOP_UNITS) {
                    stripVolDragging = true
                    syncStrip()
                    strip.setVolumeDragging(true)
                }
                if (stripVolDragging && stripVolMaxStep > 0) {
                    val step = CameraStripVolume.dragStep(stripVolStartStep, stripVolMaxStep, stripVolDownY, e.y)
                    val smoothFrac = (
                        (stripVolStartStep.toFloat() / stripVolMaxStep.toFloat()) +
                            (stripVolDownY - e.y) / CameraStripVolume.DRAG_TRAVEL_UNITS
                        ).coerceIn(0f, 1f)
                    strip.setVolume(smoothFrac, reveal = true)
                    if (step != stripVolLastStep) {
                        stripVolLastStep = step
                        queueMediaVolumeStep(step)
                        shellHaptic(HapticCue.TICK)
                    }
                }
                true
            }
            is RearTouches.Up -> {
                val wasDragged = stripVolDragging
                if (wasDragged && stripVolMaxStep > 0 && stripVolLastStep >= 0) {
                    strip.setVolume(stripVolLastStep.toFloat() / stripVolMaxStep.toFloat(), reveal = true)
                }
                if (wasDragged) strip.setVolumeDragging(false)
                stripVolArmed = false
                stripVolDragging = false
                wasDragged
            }
        }
    }

    /** Keep CameraStrip in full letterbox mode for confined guests, volume-only overlay everywhere else awake, and hidden in AOD/dozing. */
    private fun syncStrip() {
        val g = guest
        val awakeOnRear = placedDisplayId >= 0 && !panelAod && !dozing && !pocketed
        val hasGuestChrome = awakeOnRear && g?.keptRight == true && g.onTop && !lockVeiled &&
            g.privateDisplay != hiddenLaunchDisplayId && closeMorphToken < 0 && !(sheetUp && sheetStaticDrawer)
        strip.setStripBackground(hasGuestChrome)
        strip.dark = !awakeOnRear
        if (awakeOnRear) {
            strip.follow(if (hasGuestChrome) privateApp else null)
            strip.show(null)
        } else {
            strip.hide()
        }
    }

    /**
     * The guest's chrome up: on a private display, the camera strip beside it (else volume overlay only).
     */
    private fun chromeShow() = syncStrip()

    /** The guest's chrome down: updates strip to volume-only mode over panel, or hides when dark. */
    private fun chromeHide() = syncStrip()

    /** [onTop] on whatever guest has [task] now; true if this call changed it. */
    private fun markOnTop(task: Int, onTop: Boolean): Boolean {
        while (true) {
            val g = guestRef.get() ?: return false
            if (g.task != task || g.onTop == onTop) return false
            if (guestRef.compareAndSet(g, g.copy(onTop = onTop))) {
                syncGuestHold()
                syncPrivate()
                return true
            }
        }
    }

    /**
     * The pinned apps' names and icons, as the main app last sent them. Stored as received
     * (WebP bytes); ShellSheet.apps decodes them all at once on the binder thread that hands
     * them over, so drawing never decodes, and the snapshot keeps each decoded icon.
     * Replaced whole, never edited, so a reader holding one sees a consistent list.
     */
    @Volatile var portalApps: PortalAppsSnapshot = PortalAppsSnapshot.EMPTY
        private set

    override fun setPortalApps(apps: android.os.Bundle?) {
        portalApps = PortalAppsSnapshot.fromBundle(apps)
        shellSheet?.apps(portalApps)
        repage()
    }

    /** The portal grid's size (PanelConfig.portalGrid), from the last payload. */
    @Volatile private var portalGrid = com.newrearui.launcher.data.PortalGrid.R3C3
    /** The apps as a dome, not the grid (PanelConfig.portalDome), from the last payload. */
    @Volatile private var portalDome = false
    @Volatile private var portalDomeScale = 1f
    /** Where the dome is turned to, and going. Under [sheetLock]. */
    private val dome = DomeMotion()
    /** This finger is turning the dome. Under [sheetLock]. */
    private var domeHeld = false

    /** The apps' names under their icons on the back (PanelConfig.portalAppNames), from the last payload. */
    @Volatile private var portalNames = true
    /**
     * Apps kept right of the cameras (PanelConfig.portalConfined, with the switches made on the
     * back laid over it, [confinedEdits]); every other guest is fullscreen. Written under [dpiLock].
     */
    @Volatile private var portalConfined: Set<String> = emptySet()
    private val confinedEdits = ConfinedEdits()

    /**
     * The pinned apps or the grid changed: the pages follow, an open sheet's with them. On
     * [sheetClock]: this comes from show() and update() under [placing], and the reader may
     * hold the sheet's lock for a while (the sheet's first making loads the font).
     */
    private fun repage() {
        runCatching {
            sheetClock.execute {
                synchronized(sheetLock) {
                    sheetLayout().let { pager.stride = it.pageStride; pager.pages = it.pages }
                    if (sheetUp) shellSheet?.page(pager.position(android.os.SystemClock.uptimeMillis()))
                }
            }
        }
    }

    /** The rear display's layer stack, from dumpsys display; 1 on the 17 Pro, as measured. */
    private fun rearLayerStack(): Int {
        val dump = exec("dumpsys display | grep -iE 'mDisplayId=${Panel.DISPLAY_ID}|layerStack' | head -40")
        return rearLayerStackPattern.find(dump)
            ?.groupValues?.get(1)?.toIntOrNull() ?: Panel.DISPLAY_ID
    }

    private val rearLayerStackPattern =
        Regex("""mDisplayId=${Panel.DISPLAY_ID}\b[\s\S]*?[lL]ayerStack[ =](\d+)""")

    /**
     * The frame follows the config's colour, and the guest's density the config's DPI: a
     * new payload may carry a new value for the app that is the guest right now.
     */
    private fun styleFrame(payload: String) {
        if (CalibrateMode.isCalibrate(payload)) return
        try {
            val config = StatePayload.decode(payload).config
            portalFrameColor = config.portalFrameColor
            lockedNoticeText = config.lockedNoticeText
            swapTopPulls = config.swapTopPulls
            val nextTimeoutMs = RearTimeout.ms(config.rearTimeoutSeconds)
            if (rearTimeoutMs != nextTimeoutMs) {
                rearTimeoutMs = nextTimeoutMs
                syncGuestHold()
            }
            synchronized(sheetLock) { gestures?.swapTopPulls = swapTopPulls }
            controlCenter.swapTopPulls = swapTopPulls
            notices.swapTopPulls = swapTopPulls
            shellSheet?.frameColor(config.portalFrameColor)
            val shownPkg = guest?.pkg
            val dpiWas = shownPkg?.let { portalDpi[it] }
            val widthWas = shownPkg?.let { portalWidth[it] }
            val rotationWas = shownPkg?.let { portalRotation[it] }
            synchronized(dpiLock) {
                val rotations = rotationEdits.overlay(config.portalRotation, android.os.SystemClock.uptimeMillis())
                if (rotations != portalRotation) {
                    portalRotation = rotations
                    shellSheet?.rotationValues(rotations)
                }
            }
            setPortalDpi { dpiEdits.overlay(config.portalDpi, android.os.SystemClock.uptimeMillis()) }
            val widths = synchronized(dpiLock) { widthEdits.overlay(config.portalWidth, android.os.SystemClock.uptimeMillis()) }
            if (widths != portalWidth) setPortalWidth { widths }
            // The guest's DPI or width set on the front: it restarts with it now (sizes read at start).
            if (shownPkg != null && !sheetUp && (portalDpi[shownPkg] != dpiWas || portalWidth[shownPkg] != widthWas || portalRotation[shownPkg] != rotationWas)) {
                restartGuest(shownPkg, "its size changed on the front")
            }
            sheetLook = Triple(config.theme, config.glassStyle, config.materialYouColors)
            sheetSeeThrough = config.glassSeeThrough
            sheetGlassEnabled = config.glassOnPortal
            sheetGlassElements = config.glassElements
            sheetTextColor = config.portalTextColor
            sheetAppNameColor = config.portalAppNameColor
            recordPill.glassEnabled = config.isGlassEnabledFor(com.newrearui.launcher.data.GlassElementKey.RECORD_PILL)
            recordPill.glassStyle = config.glassStyleFor(com.newrearui.launcher.data.GlassElementKey.RECORD_PILL)
            val stripAccent = when (config.effectiveBackdrop) {
                com.newrearui.launcher.data.BackdropKind.SHADER -> when (config.shader) {
                    "bends", "stock" -> config.clockColor ?: config.materialYouColors.primary
                    else -> config.shaderColor
                }
                com.newrearui.launcher.data.BackdropKind.COLOR -> config.background
                else -> config.materialYouColors.primary
            }
            strip.theme(config.theme, config.glassStyle, config.materialYouColors, stripAccent)
            controlCenter.theme(config.theme, config.glassStyle, config.background, config.materialYouColors, config.primaryQuickTile, glassEnabled = config.glassOnControlCenter, seeThrough = config.glassSeeThrough, elements = config.glassElements, hyperOsLook = config.glassHyperOsControlCenter)
            notices.privacy(config)
            notices.theme(config.theme, config.glassStyle, config.notificationTint, config.notificationGround, config.materialYouColors, glassEnabled = config.glassOnNotifications, seeThrough = config.glassSeeThrough, elements = config.glassElements, bodyText = config.notificationBodyTint)
            noticesOn = true
            noticesPop = config.noticesOverApps
            notices.bannerHoldMs = BannerTime.holdMs(config.noticeBannerSeconds)
            shellSheet?.theme(config.theme, config.glassStyle, config.materialYouColors, seeThrough = config.glassSeeThrough, glassEnabled = config.glassOnPortal, elements = config.glassElements)
            shellSheet?.textColor(config.portalTextColor)
            shellSheet?.appNameColor(config.portalAppNameColor)
            // Handed on with every payload (the sheet ignores what it has already): a sheet
            // being made between this write and its publication picks it up there.
            val fixedGrid = com.newrearui.launcher.data.PortalGrid.R3C3
            val regrid = portalGrid != fixedGrid
            portalGrid = fixedGrid
            shellSheet?.grid(fixedGrid)
            if (regrid) repage()
            portalNames = config.portalAppNames
            shellSheet?.names(config.portalAppNames)
            portalDome = config.portalDome
            portalDomeScale = config.domeScale
            shellSheet?.dome(config.portalDome)
            shellSheet?.domeScale(config.domeScale)
            // An app kept right of the cameras, or let back, while it is the guest: relaunched
            // in its new place — on the mode worker, not this binder thread (update() is the app's).
            val confined = synchronized(dpiLock) { confinedEdits.overlay(config.portalConfined, android.os.SystemClock.uptimeMillis()) }
            if (portalConfined != confined) {
                // Switched on the front: off is the whole rear even for one seen letterboxed.
                (portalConfined - confined).forEach(::wantedWhole)
                wholeAnyway.removeAll(confined - portalConfined)
                portalConfined = confined
                syncSheetKeepRight()
                relaunchLater("its camera area setting changed")
            }
            restyleSheetFace(config.theme to config.font)
        } catch (e: Exception) {
            Log.w(TAG, "portal frame: no style from the payload: ${e.message}")
            return
        }
        syncDensity("a new payload")
    }

    /**
     * DPI PER APP: display 1's density follows the guest; one on a private display has that
     * display's instead ([syncPrivateDensity]), and the rear stays as it is. A guest has its own
     * (config.portalDpi, see [RearDensity]) for as long as it IS the guest — on top, behind
     * the panel, still being placed — so Panel / Resume never relayout it twice, and it
     * lands laid out once at its own DPI because that is set before its move. The display's
     * own density (the [baselineDensity]) comes back only when the guest ends (dropGuest, so
     * endGuest; hide(); destroy()) or when a third app has the rear (the keep-alive's USUAL
     * branch; the panel re-placed over it is a live guest's again, so that takes the guest's
     * back). Each change relayouts everything on display 1 — the panel declares
     * configChanges density, so it is untouched — so `wm density` runs only when the wanted
     * value differs from [currentDensity], and the keep-alive's per-tick call costs a
     * comparison, never a dump.
     *
     * The baseline is what the FIRST read found, not "no override": display 1 may carry an
     * override that is not ours (the panel was measured at 450, 380 after one), and that
     * one is restored with `wm density <baseline>`, never wiped by `reset`.
     *
     * Its own lock, [densityLock], not [placing]: the keep-alive's guest branches run off
     * [placing] on purpose — it is held through a launch's settle and survive waits, seconds
     * at a time — and taking it here would stall them behind any launch. [densityLock] is a
     * leaf: taken inside [placing] (launch, show, end), never the other way round. Each call
     * reads the guest afresh under it, so whichever call runs last applies the latest
     * state; two threads can never leave an older value set after a newer one.
     *
     * Shizuku killing the service outright is out of our hands: the override then survives
     * on display 1. For that, a marker `<applied>,<baseline or ->` goes into the global
     * setting [DENSITY_MARKER] BEFORE each override of ours and is deleted once the
     * baseline is back; the next service's first read calls the override it finds ours
     * only if the marker lists it ([DensityDump.start]), and then restores the marker's
     * baseline instead of keeping ours as the display's own. A change from one of ours to
     * another lists both (`300+310,380`) until it has taken.
     *
     * A command that was refused (non-zero exit, an error printed) is known not to have
     * happened, and the marker is put back. One that was interrupted or never started may
     * or may not have happened: the marker is left as written — it covers both outcomes —
     * and [densityKnown] goes false, so the next call reads `wm density` again before it
     * trusts [currentDensity].
     */
    private val densityLock = Any()
    /** Whether display 1's density has been read yet (once per service). Under [densityLock]. */
    private var densityRead = false
    /** False after a command whose outcome is unknown: [currentDensity] is re-read first. Under [densityLock]. */
    private var densityKnown = true
    /** Display 1's own override as first found (null = none): what comes back. Under [densityLock]. */
    private var baselineDensity: Int? = null
    /** The override on display 1 now, as far as this service knows. Under [densityLock]. */
    private var currentDensity: Int? = null
    /** The last change refused, so a refusal is logged once, not every tick. Under [densityLock]. */
    private var refusedDensity: String? = null
    /** Set by destroy(): nothing may apply a density after its restore. Under [densityLock]. */
    private var densityClosed = false
    /** No re-read after an unknown outcome before this uptime (ms), so a failing exec is not retried every tick. Under [densityLock]. */
    private var rereadNotBefore = 0L
    /** Display 1's physical density, for the log. */
    private var physicalDensity = DensityDump.FALLBACK
    /**
     * The config's per-app DPI, from the latest payload, with the changes made on the back
     * laid over it until a payload carries them ([dpiEdits]). Written under [dpiLock].
     */
    @Volatile private var portalDpi: Map<String, Int> = emptyMap()

    /**
     * How wide each app kept right of the cameras is (config.portalWidth, see [GuestWidth]), with
     * the widths set on the back laid over it until a payload carries them ([widthEdits]).
     * Written under [dpiLock].
     */
    @Volatile private var portalWidth: Map<String, Int> = emptyMap()
    @Volatile private var portalRotation: Map<String, Int> = emptyMap()
    /** The portal frame's colour, for the sheet's width preview. */
    @Volatile private var portalFrameColor = 0xFFB14CFF.toInt()
    /** Display 1's own density as the first read found it (its override, else its physical); null before. */
    @Volatile private var densityDefault: Int? = null

    /**
     * Display 1 at the density the guest calls for: its own for any live guest, else the
     * baseline. [thirdOnTop]: another app has the rear, which is shown at the baseline.
     */
    private fun syncDensity(why: String, thirdOnTop: Boolean = false) = synchronized(densityLock) {
        if (densityClosed) return@synchronized
        val g = guest
        applyDensity(if (thirdOnTop) null else RearDensity.target(g?.pkg, g != null && !g.onPrivate, portalDpi), why)
        syncPrivateDensity(g)
    }

    /** [g], if it is on a private display, at its density there: a comparison unless it changed. */
    private fun syncPrivateDensity(g: Guest?) {
        if (g == null || !g.onPrivate) return
        val changed = privateDisplay?.takeIf { it.displayId == g.privateDisplay }?.density(RearDensity.ofPrivate(g.pkg, portalDpi, geometry))
        // It relayouts in its own time: another density can letterbox it otherwise.
        if (changed == true) appRectSoon("its density changed")
    }

    /**
     * Under [densityLock]. [guestDpi] null = the baseline. Nothing is changed until the
     * first read has worked: without it the baseline is unknown, and guessing it is how an
     * override that is not ours gets wiped. A command that did not take leaves
     * [currentDensity] as it was, so the next call retries.
     */
    private fun applyDensity(guestDpi: Int?, why: String) {
        if (!readDensity()) return
        if (!densityKnown) {
            if (android.os.SystemClock.elapsedRealtime() < rereadNotBefore) return
            val d = (execChecked("wm density -d ${Panel.DISPLAY_ID}") as? Run.Ok)?.let { DensityDump.parse(it.out) }
            if (d?.physical == null) {
                rereadNotBefore = android.os.SystemClock.elapsedRealtime() + REREAD_BACKOFF_MS
                return
            }
            currentDensity = d.override
            densityKnown = true
            Log.i(TAG, "density: display ${Panel.DISPLAY_ID} re-read after an unfinished change — ${d.override ?: "no override"}")
        }
        val wanted = guestDpi ?: baselineDensity
        val cur = currentDensity
        if (wanted == cur) return
        val ours = wanted != null && wanted != baselineDensity
        val curOurs = cur != null && cur != baselineDensity
        // The marker first: a service killed between the two finds an override the marker
        // lists either way. From one of ours to another it lists both, until this takes.
        if (ours) {
            val put = execChecked("settings put global $DENSITY_MARKER ${DensityDump.marker(wanted!!, baselineDensity, from = if (curOurs) cur else null)}")
            if (put !is Run.Ok) { densityFailed(put, wanted, why, "the marker"); return }
        }
        val run = execChecked(
            if (wanted != null) "wm density $wanted -d ${Panel.DISPLAY_ID}"
            else "wm density reset -d ${Panel.DISPLAY_ID}"
        )
        if (run !is Run.Ok) {
            densityFailed(run, wanted, why, "the change")
            // Refused, so known not to have happened: the marker back to what is really
            // there. Unknown, it stays as written — it covers both outcomes.
            if (run is Run.Refused && ours) execChecked(
                if (curOurs) "settings put global $DENSITY_MARKER ${DensityDump.marker(cur!!, baselineDensity)}"
                else "settings delete global $DENSITY_MARKER"
            )
            return
        }
        currentDensity = wanted
        refusedDensity = null
        // After the change, never before: killed in between, the marker still covers it.
        if (!ours) execChecked("settings delete global $DENSITY_MARKER")
        else if (curOurs) execChecked("settings put global $DENSITY_MARKER ${DensityDump.marker(wanted!!, baselineDensity)}")
        Log.i(TAG, "density: display ${Panel.DISPLAY_ID} at " +
            (if (ours) "$wanted dpi" else "its own ${wanted ?: physicalDensity} dpi") + " — $why")
        // A guest that is placed on the rear keeps its shape through the relayout. One still
        // landing is shaped after its move. One on a private display was not touched by this.
        guest?.takeIf { it.placed && !it.hiddenOnFront && !it.onPrivate }?.let { g ->
            shapeGuest(g.task, g.pkg, "the density changed")
        }
    }

    /** A step that did not take: logged once per target; an unknown outcome is re-read next time. */
    private fun densityFailed(run: Run, wanted: Int?, why: String, step: String) {
        if (run is Run.Unknown) densityKnown = false
        val key = wanted?.toString() ?: "reset"
        if (refusedDensity == key) return
        refusedDensity = key
        val detail = when (run) {
            is Run.Refused -> "refused: ${run.out.take(200)}"
            else -> "did not finish (interrupted or never started) — re-read next time"
        }
        Log.w(TAG, "density: $key — $step $detail — $why")
    }

    /** The first read: display 1's override and our marker, once. Under [densityLock]. */
    private fun readDensity(): Boolean {
        if (densityRead) return true
        val dump = execChecked("wm density -d ${Panel.DISPLAY_ID}")
        val d = (dump as? Run.Ok)?.let { DensityDump.parse(it.out) }
        val marker = if (d?.physical != null) execChecked("settings get global $DENSITY_MARKER") as? Run.Ok else null
        if (d?.physical == null || marker == null) {
            if (refusedDensity != "read") {
                refusedDensity = "read"
                Log.w(TAG, "density: display ${Panel.DISPLAY_ID} unreadable — leaving it alone: $dump")
            }
            return false
        }
        val start = DensityDump.start(d.override, marker.out)
        densityRead = true
        densityKnown = true
        refusedDensity = null
        physicalDensity = d.physical
        baselineDensity = start.baseline
        densityDefault = start.baseline ?: d.physical
        shellSheet?.dpiDefault(sliderDefault())
        currentDensity = d.override
        if (!start.ours && DensityDump.parseMarker(marker.out) != null) execChecked("settings delete global $DENSITY_MARKER")
        Log.i(TAG, "density: display ${Panel.DISPLAY_ID} is ${d.physical} dpi" +
            (d.override?.let { if (start.ours) ", still at our $it from a service that died — restoring" else ", its own override $it kept" } ?: ""))
        return true
    }

    /**
     * The back blurred and dimmed while one app gives way to another there (GuestCurtain),
     * round [work]: up as it starts, clear again once it is done, whatever came of it.
     */
    private inline fun <T> curtained(work: () -> T): T {
        val c = runCatching { curtain }.getOrNull()
        runCatching { c?.rise() }
        try {
            return work()
        } finally {
            runCatching { c?.fall() }
        }
    }

    private val curtain by lazy { GuestCurtain(rearLayerStack(), geometry) }
    private val iconOpen by lazy { IconOpenOverlay(rearLayerStack(), geometry) }

    override fun launchGuest(pkg: String?, displayId: Int): Boolean {
        // Nothing to launch, nothing to cover.
        if (displayId < 0 || pkg == null || placedDisplayId < 0) return launchGuestNow(pkg, displayId)
        return curtained { launchGuestNow(pkg, displayId) }
    }

    private fun launchGuestNow(
        pkg: String?,
        displayId: Int,
        openFromIcon: android.graphics.RectF? = null,
        openSheetSession: Long = -1L,
        openOverlayToken: Int = -1,
        launchSeqId: Long = -1L,
    ): Boolean = synchronized(placing) {
        if (launchSeqId >= 0L && launchSeqId != launchSeq) return@synchronized false
        if (openOverlayToken >= 0 && iconOpen.isOpenInterrupted(openOverlayToken)) return@synchronized false
        if (displayId < 0 || pkg == null || !PACKAGE_NAME.matches(pkg) || !GuestTask.sendable(pkg, PKG)) {
            return@synchronized false
        }
        // No panel placed means no keep-alive running, and nothing would ever see the
        // guest leave: its frame and watcher would outlive it.
        if (placedDisplayId < 0) { Log.w(TAG, "portal: no panel placed — not launching $pkg"); return@synchronized false }
        // Resolved before anything moves: an app with no launcher activity changes nothing.
        val component = launcherOf(pkg)
        if (component == null) {
            Log.w(TAG, "portal: no launcher activity for $pkg"); return@synchronized false
        }
        // A Back before this launch says nothing about it: an app's next launch may reuse the
        // task a Back closed or sent behind, and a trampoline dying in its survive wait would
        // then read as closed by the user, not retried.
        backedTask = -1
        // The switch under the slider turned off is somebody asking for the whole rear: it is tried, and not taken back.
        val askedWholeRear = wholeRearAsked
        wholeRearAsked = false
        val wantPrivate = pkg in portalConfined || pkg in letterboxed || defaultKeptRight(pkg) ||
            guest?.let { it.pkg == pkg && it.lockRetried } == true
        var privateRefused = false
        // The same app, in the other place than it is: it ends there, and starts here. Its picture
        // taken first, while there is one, and carried through to the reveal: taken after, it would
        // be of the panel, shown for the length of the start. Whatever does not use it, this lets go.
        // Restarted for a new size: ended where it is, process and all, and started again.
        val restart = restartFor == pkg
        // Read once: the survive wait lets go of [placing], and another open of the same app in it is not a restart.
        restartFor = null
        val carried = guest?.takeIf { it.pkg == pkg && (it.keptRight != wantPrivate || restart) }?.let { g ->
            (if (!dozing) coverRear(displayId) else null).also { endForRelaunch(g, kill = restart) }
        }
        try {
        // Every app on a display of its own, right of the cameras or over the whole rear: on the
        // rear itself HyperOS gives it no keyboard (PrivateDisplay.open). The rear itself is what
        // is left when there is none to be had, as it always was; and the same app again, already
        // there, stays there.
        val again = guest?.takeIf { it.pkg == pkg }
        if (again != null && again.onPrivate) {
            if (openOverlayToken >= 0) {
                fun deferDropAgain() {
                    val interruptedByUser = iconOpen.isOpenInterrupted(openOverlayToken)
                    val superseded = launchSeqId >= 0L && launchSeq != launchSeqId && !interruptedByUser
                    if (superseded) return
                    val expectedSeq = if (interruptedByUser) interruptCommitSeq else if (launchSeqId >= 0L) launchSeqId else launchSeq
                    if (expectedSeq <= 0L) return
                    iconOpen.runAfterClose(openOverlayToken) {
                        synchronized(placing) {
                            if (launchSeq == expectedSeq && guest?.task == again.task) {
                                dropGuest("reopen interrupted by user close")
                            }
                        }
                    }
                }
                val expandedOk = iconOpen.awaitExpanded(openOverlayToken)
                if (!expandedOk || iconOpen.isOpenInterrupted(openOverlayToken) || (launchSeqId >= 0L && launchSeqId != launchSeq)) {
                    deferDropAgain()
                    return@synchronized false
                }
                val revealed = synchronized(sheetLock) {
                    if ((launchSeqId >= 0L && launchSeqId != launchSeq) || !iconOpen.tryBeginReveal(openOverlayToken)) {
                        false
                    } else {
                        // Reveal locked + restore layer + uncover + sheetDown atomically under ONE sheetLock -> 0ms dead window!
                        privateDisplay?.takeIf { it.displayId == again.privateDisplay }?.resetClose(restore = true)
                        if (hiddenLaunchDisplayId == again.privateDisplay) {
                            hiddenLaunchDisplayId = -1
                            syncPrivate()
                        }
                        if (sheetUp && sheetSession == openSheetSession) {
                            afterShut = {
                                stripFor()
                                iconOpen.reveal(openOverlayToken)
                            }
                            sheetDown(forReveal = true)
                        } else {
                            stripFor()
                            iconOpen.reveal(openOverlayToken)
                        }
                        true
                    }
                }
                if (!revealed) {
                    deferDropAgain()
                    return@synchronized false
                }
            } else if (openFromIcon != null && openSheetSession >= 0L) {
                synchronized(sheetLock) { if (sheetUp && sheetSession == openSheetSession) sheetDown() }
            }
            return@synchronized openAgainOnPrivate(again, component, displayId)
        }
        if (again == null) {
            if (launchSeqId >= 0L && launchSeqId != launchSeq) return@synchronized false
            if (openOverlayToken >= 0 && iconOpen.isOpenInterrupted(openOverlayToken)) return@synchronized false
            // If an earlier aborted mid-open launch left an unrevealed PrivateDisplay behind,
            // release it BEFORE creating a new one so at most ONE VirtualDisplay ever exists!
            val staleHidden = guest?.takeIf { it.onPrivate && it.privateDisplay == hiddenLaunchDisplayId }
            if (staleHidden != null) {
                dropGuest("${staleHidden.pkg} superseded mid-open before launching $pkg")
            }
            freshen(pkg)
            if (launchSeqId >= 0L && launchSeqId != launchSeq) return@synchronized false
            if (openOverlayToken >= 0 && iconOpen.isOpenInterrupted(openOverlayToken)) return@synchronized false
            val pd = openPrivate(pkg, wide = !wantPrivate)
            if (pd != null) {
                if ((launchSeqId >= 0L && launchSeqId != launchSeq) ||
                    (openOverlayToken >= 0 && iconOpen.isOpenInterrupted(openOverlayToken))
                ) {
                    pd.release()
                    return@synchronized false
                }
                return@synchronized launchOnPrivate(
                    pkg, component, displayId, pd, carried,
                    openFromIcon = openFromIcon, openSheetSession = openSheetSession, openOverlayToken = openOverlayToken,
                    launchSeqId = launchSeqId,
                ).also { if (it) startedHere(pkg) }
            }
            Log.w(TAG, "portal: no private display — $pkg on the rear itself instead")
            if (wantPrivate) privateRefused = true
        }
        if ((launchSeqId >= 0L && launchSeqId != launchSeq) ||
            (openOverlayToken >= 0 && iconOpen.isOpenInterrupted(openOverlayToken))
        ) {
            return@synchronized false
        }
        if (openOverlayToken >= 0) iconOpen.cancel(openOverlayToken)
        if (openFromIcon != null && openSheetSession >= 0L) {
            synchronized(sheetLock) { if (sheetUp && sheetSession == openSheetSession) sheetDown() }
        }
        // One guest at a time: the old one goes to the front, alive — never killed. Not yet:
        // it stays on the rear, live, while the new one starts and settles on the front, and
        // leaves under the cover, as the new one comes in.
        val old = guest?.takeIf { it.pkg != pkg }
        // A new app coming in — over the panel, or in place of another: covered and revealed.
        // The same app again moves nothing on the rear.
        val arriving = guest?.pkg != pkg
        repeat(2) { attempt ->
            val first = attempt == 0
            // Asked for on the front by name: with the old guest still on the rear, where an
            // unspecified start lands is not ours to guess. The same app again is left to
            // land where its task is.
            val start = startSettled(component, pkg, front = arriving) { closed ->
                LockRetry.applies(closed, wantPrivate, privateRefused, retried = !first || askedWholeRear) { keyguardShowing() }
            }
            // Nothing on the rear has changed yet, and the cover is not up: one smooth open from here.
            if (start == Started.ClosedBehindLock) {
                Log.i(TAG, "portal: $pkg closed itself behind the lock — on a private display instead")
                val pd = openPrivate(pkg, wide = false)
                if (pd != null) return@synchronized launchOnPrivate(pkg, component, displayId, pd, carried, lockRetried = true).also { if (it) startedHere(pkg) }
            }
            val task = (start as? Started.Task)?.id
            if (task == null) {
                // Nothing on the rear has changed yet: an old guest is still the guest.
                if (first && old != null && guest == old) {
                    Log.w(TAG, "portal: $pkg never started — ${old.pkg} stays")
                    return@synchronized false
                }
                endGuest("never started"); return@synchronized false
            }
            // The rear as it is, over everything (GuestCover), before anything on it moves:
            // the old guest's leaving, the density's change and the new app's first frames
            // happen under it. Not on a rear asleep, nor for the same app again. The frame
            // (one guest to the next) is left out of the picture, and the live one stays up
            // over it the whole way; where it could not be left out, it is in the picture,
            // and the live one fades out as it goes and back in after the reveal.
            val cover = if (first && arriving && !dozing) carried ?: coverRear(displayId) else null
            if (first && old != null) {
                moveToDisplay(old.task, 0); shapeForFront(old.task)
                if (old.onPrivate) closePrivate("${old.pkg} went to the front")
            }
            guest = Guest(pkg, task, onTop = false)
            // Before the move, so it lands laid out once at its own DPI (see syncDensity).
            syncDensity("$pkg is landing")
            moveToDisplay(task, displayId)
            // After the move: what a launch reused may be in multi-window from anywhere.
            shapeGuest(task, pkg, "it landed")
            wake(displayId)
            val movedAt = android.os.SystemClock.uptimeMillis()
            // Uncovered, the frame comes up as the app lands, not after the survive wait;
            // show() is idempotent, so guestPlaced() below does not start a second one.
            // Uncovered, as it draws.
            if (cover == null) { awaitDrawn(pkg, task, displayId); chromeShow() }
            // Landed: the sheet's guest from now, so a pull during the survive wait has its
            // buttons from the first frame (they used to come in when it was placed).
            guest = Guest(pkg, task, onTop = true, landed = true)
            syncSheetGuest()
            // Covered: revealed once it has drawn, and the frame faded in after it (still up
            // from the guest before, it stays) — never before the app.
            if (cover != null) {
                // Before the reveal: the strip of a private guest before it, gone.
                reveal(cover, pkg, displayId, { stripFor() }) { drawnOn(pkg, task, displayId) }
                if (guest?.let { it.task == task && it.onTop } == true) chromeShow()
            }
            // Release launch curtain immediately once the app has drawn — never freeze the user for the 2s trampoline watch!
            releaseCurtain()
            // A task gone within two seconds of the move was a trampoline the move
            // relaunched (Shazam, measured); once more from the start, then give up.
            if (!surviveWait(movedAt, task)) return@synchronized true
            val entry = GuestTask.byId(exec("am stack list"), task)
            if (entry != null && entry.display == displayId) {
                guest = Guest(pkg, task, onTop = guest?.onTop != false, landed = true)
                Log.i(TAG, "portal: $pkg is the guest, task $task")
                guestPlaced(displayId)
                return@synchronized true
            }
            // Closed by a Back in the wait (at its root): over, not a failed move to retry.
            if (PortalAction.vanished(closedByUser = backedTask == task) == PortalAction.Vanished.OVER) {
                Log.i(TAG, "portal: $pkg's task $task closed on a Back in its survive wait — not relaunched")
                if (dozing) dropGuest("its task closed on Back") else endGuest("its task closed on Back")
                return@synchronized false
            }
            chromeHide()
            // Not landed after all: no buttons for a task that is gone.
            guest = Guest(pkg, task, onTop = false)
            syncSheetGuest()
            Log.w(TAG, "portal: $pkg's task $task did not survive the move (try ${attempt + 1})")
        }
        endGuest("did not stay on the rear")
        false
        } finally {
            // Safe on one its reveal has already taken off.
            carried?.remove()
        }
    }

    /**
     * The wait, from [since], to see a just-started guest's [task] last ([GUEST_SURVIVE_MS]): a
     * trampoline the start relaunched dies inside it. WITHOUT HOLDING [placing] — the caller's —
     * which it gives up for the wait (Object.wait) and takes back after: held, a Close, a Front or
     * the next app asked for in those two seconds waited them out behind it, and read as the
     * rear being slow to close an app just opened (2026-11-09). False when somebody else changed
     * the guest meanwhile (closed it, sent it to the front, opened another): the launch is then
     * over, theirs to have decided, and nothing of it is undone. Under [placing].
     */
    private fun surviveWait(since: Long, task: Int): Boolean {
        val lock = placing as java.lang.Object
        while (true) {
            val left = GUEST_SURVIVE_MS - (android.os.SystemClock.uptimeMillis() - since)
            if (left <= 0) break
            lock.wait(left)
        }
        val g = guest
        if (g == null || g.task != task) {
            Log.i(TAG, "portal: task $task changed hands in its survive wait — ${g?.pkg ?: "no guest"} now; the launch is over")
            return false
        }
        return true
    }

    /** The rear's layer stack for the guests' covers, read once. */
    private val coverStack by lazy { rearLayerStack() }

    /**
     * The rear (display [displayId]) as it shows now, on a cover over it (GuestCover); null
     * when there can be none, and the guest arrives uncovered, as it always did.
     */
    private fun coverRear(displayId: Int): GuestCover? {
        // A guest on a private display up: what shows is our layers, which the rear's capture has
        // nothing of. Its own picture, or none: never the panel's in its place.
        val g = guest
        if (g != null && g.onPrivate && g.onTop) {
            val cover = privatePicture()?.let { GuestCover.ofPicture(coverStack, geometry, it) }
            Log.i(TAG, if (cover != null) "portal: the rear covered with ${g.pkg}'s own picture" else "portal: no picture of ${g.pkg} — no cover")
            return cover
        }
        val at = android.os.SystemClock.uptimeMillis()
        return GuestCover.up(coverStack, geometry, displayId, null) { screencapRear() }
            ?.also {
                Log.i(TAG, "portal: the rear covered in ${android.os.SystemClock.uptimeMillis() - at} ms" +
                    if (it.frameLeftOut) ", the frame left out" else "")
            }
    }

    /** The launcher activity of [pkg], or null: fit to go into a shell command. */
    private fun launcherOf(pkg: String): String? =
        exec("cmd package resolve-activity --brief -c android.intent.category.LAUNCHER $pkg")
            .lines().lastOrNull()?.trim()?.takeIf { COMPONENT.matches(it) }

    // -- a guest on a private display -------------------------------------------------------
    //
    // See PrivateDisplay for why and what it is. Launched there rather than started on the front
    // and moved: no trick to get a task onto the rear, no density to set on anything else, and the
    // panel stays where it is, on the rear, under our layers. Everything else about a guest —
    // its frame, the sheet and its slider, the control centre, the hold, the freezer's list — is
    // as for one on the rear, off the same Guest. What differs, each in its place below: Panel and
    // Resume only hide and show a layer (HIDE_LAYERS, SHOW_LAYERS); the keep-alive asks after it
    // by its task on its display (privateTick); Back is a key on its display; and the fingers go
    // to it from the service's one touch reader (forwardOpen).

    /** The display of the guest kept right of the cameras; null with none. Under [placing], any thread may read it. */
    @Volatile private var privateDisplay: PrivateDisplay? = null

    /**
     * Where the private guest's app stands on the rear (GuestShape.appOnRear); null before it is
     * read, the whole area. What the frame runs round and where the strip's colour is read.
     */
    @Volatile private var privateApp: GuestShape.Bounds? = null

    /**
     * [privateApp] read again (TaskRead, one binder call, never on the touch path), and the frame
     * following if it moved. As it draws, as it comes back, after a density change, and on the
     * keep-alive's tick for what nobody tells us: an app rotating, another of its activities. Any
     * thread but the reader.
     */
    private fun syncAppRect(why: String) {
        val g = guestRef.get()?.takeIf { it.onPrivate } ?: return
        val seen = TaskRead.of(g.task) as? TaskRead.Seen ?: return
        // In the display's rows, its hidden top among them: the rear's are that many fewer.
        val pd = privateDisplay?.takeIf { it.displayId == g.privateDisplay } ?: return
        val onDisplay = seen.bounds?.let(pd.rotation::physical)
        val rect = GuestShape.appOnRear(geometry, onDisplay, privateArea())
        if (rect == privateApp) return
        privateApp = rect
        if (g.placed && g.wide && g.pkg !in wholeAnyway && GuestShape.letterboxedUnderLenses(geometry, rect) && letterboxed.add(g.pkg)) {
            Log.i(TAG, "portal: ${g.pkg} letterboxed under the lenses (x ${rect.left}–${rect.right}) — right of the cameras instead")
            relaunchLater("letterboxed under the lenses")
        }
        strip.follow(rect)
        strip.poke()
        Log.i(TAG, "portal: ${g.pkg} stands at x ${rect.left}–${rect.right}, y ${rect.top}–${rect.bottom} — $why")
    }

    /** [syncAppRect] a moment from now, on the hold's thread: the app has not relaid out yet. */
    private fun appRectSoon(why: String) {
        runCatching {
            holdHandler.postDelayed({
                try { syncAppRect(why) } catch (e: Throwable) { Log.w(TAG, "portal: the app's rectangle not read", e) }
            }, APP_RECT_SOON_MS)
        }
    }

    /**
     * What the rear shows of a private guest, as a whole-rear picture: the strip in its colour, the
     * bars included, and the app's layer right of it (RearCapture.layer, the strip's capture, all of it). The frame is
     * not in it: live, over any cover. Null: no capture, or secure content, which comes back black
     * and is not what was there. A software bitmap, so that nothing of it depends on the layer going
     * on existing; the caller's. Before the task ends or the display goes: it is all there is of it.
     */
    private fun privatePicture(): android.graphics.Bitmap? {
        val pd = privateDisplay ?: return null
        val rear = geometry
        val area = pd.area
        return runCatching {
            val shot = ShellLayer.lease(listOf(pd.layer)) { live ->
                live.firstOrNull()?.let { RearCapture.layer(it, android.graphics.Rect(0, pd.rotation.hidden, pd.rotation.logicalWidth, pd.rotation.logicalHeight)) }
            } ?: return@runCatching null
            try {
                if (shot.secure) return@runCatching null
                val hw = android.graphics.Bitmap.wrapHardwareBuffer(shot.buffer, shot.space) ?: return@runCatching null
                val app = hw.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                hw.recycle()
                val out = android.graphics.Bitmap.createBitmap(rear.widthPx, rear.heightPx, android.graphics.Bitmap.Config.ARGB_8888)
                val c = android.graphics.Canvas(out)
                val save = c.save()
                c.translate(area.left + area.width * .5f, area.top + area.height * .5f)
                c.rotate(pd.rotation.turns * 90f)
                c.drawBitmap(app, -app.width * .5f, -app.height * .5f, null)
                c.restoreToCount(save)
                app.recycle()
                val paint = android.graphics.Paint().apply { color = strip.color }
                if (!pd.wide) for (b in StripColor.around(rear, privateApp ?: area, strip.keyboardTop)) {
                    c.drawRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), paint)
                }
                out
            } finally {
                runCatching { shot.buffer.close() }
            }
        }.onFailure { Log.w(TAG, "portal: no picture of the app: ${(it.cause ?: it).message}") }.getOrNull()
    }

    /**
     * Before a cover slides off the panel as a private guest leaves: the panel has only just been
     * told it is no longer covered (through the app, a broadcast), and has to have drawn again to be
     * live under the picture. Not for what was never covered.
     */
    private fun awaitPanelLive(g: Guest) {
        if (g.onPrivate) Thread.sleep(PANEL_LIVE_MS)
    }

    /** A new display for [pkg] at its density, over the whole rear if [wide], not yet anyone's; null where it cannot be had. Under [placing]. */
    private fun openPrivate(pkg: String, wide: Boolean): PrivateDisplay? {
        val ctx = context ?: run { Log.w(TAG, "private display: no Context from this Shizuku"); return null }
        val pd = PrivateDisplay.open(
            ctx, coverStack, geometry, RearDensity.ofPrivate(pkg, portalDpi, geometry), wide,
            width = if (wide) null else portalWidth[pkg], hidden = statusBarPx, turns = portalRotation[pkg] ?: 0,
        ) { id ->
            exec("input -d $id keyevent KEYCODE_WAKEUP")
        } ?: return null
        // Said once more for the firmware that takes it: a portrait-locked app fills the display
        // then. It did not take on OS4.0.5.0 (the spike): such an app letterboxes, on black.
        Log.i(TAG, "private display ${pd.displayId}: ignore orientation: " +
            exec("wm set-ignore-orientation-request -d ${pd.displayId} true; wm get-ignore-orientation-request -d ${pd.displayId}"))
        return pd
    }

    /**
     * The status bar's height as apps read it (android:dimen/status_bar_height, the front's): the
     * rows each private display hides at its top (PrivateDisplay.open, HIDDEN TOP). 0 if unreadable.
     *
     * Asked of the overlay service, as the apps' resources resolve it: this process's own system
     * resources have no overlays, and gave AOSP's 78 px where HyperOS's overlay makes it 150 —
     * TikTok's tabs still 72 px down (2026-11-08).
     */
    private val statusBarPx: Int by lazy {
        val said = exec("cmd overlay lookup android android:dimen/status_bar_height")
        val m = Regex("""([0-9]+(?:\.[0-9]+)?)\s*(px|dp|dip)""").find(said)
        val px = m?.destructured?.let { (n, unit) ->
            val v = n.toFloat()
            if (unit == "px") v else v * android.content.res.Resources.getSystem().displayMetrics.density
        } ?: runCatching {
            val r = android.content.res.Resources.getSystem()
            r.getIdentifier("status_bar_height", "dimen", "android").takeIf { it != 0 }?.let { r.getDimensionPixelSize(it).toFloat() }
        }.getOrNull() ?: 0f
        Log.i(TAG, "private displays: the top ${px.toInt()} px hidden (status_bar_height: ${said.trim().take(60)})")
        Math.round(px).coerceIn(0, geometry.heightPx / 2)
    }

    /** Where the private guest's display stands on the rear; right of the lenses with none. */
    private fun privateArea(): GuestShape.Bounds = privateDisplay?.area ?: GuestShape.appArea(geometry)

    /** The display gone, and with it whatever is still on it. Move what should live off first. Any thread. */
    private fun closePrivate(why: String) {
        val pd = privateDisplay ?: return
        privateDisplay = null
        privateApp = null
        Log.i(TAG, "private display ${pd.displayId}: closing — $why")
        pd.release()
    }

    /**
     * The layer and the panel under it follow the guest: shown while it is on top, and the panel
     * told it is covered (RearActivity.setCovered). Called with every change of the guest, under
     * no lock of its own: [PrivateDisplay.show] is one transaction, and the word to the app goes
     * on a worker. Any thread.
     */
    /**
     * Private display ID kept hidden behind the App Drawer while an interruptible icon-open animation
     * is still in flight, so the drawer's live blur ALWAYS blurs the user's selected rear screen
     * (clock / weather / wallpaper) instead of the launching app's UI!
     */
    @Volatile private var hiddenLaunchDisplayId = -1

    private fun syncPrivate() {
        val g = guestRef.get()
        val shown = g != null && g.onPrivate && g.onTop && !lockVeiled && g.privateDisplay != hiddenLaunchDisplayId
        val area = privateDisplay?.takeIf { it.displayId == g?.privateDisplay }?.area
        touchForward?.appX = area?.left ?: if (g?.wide == true) 0 else geometry.cutoutPx
        touchForward?.appW = area?.width ?: 0
        privateDisplay?.takeIf { it.displayId == g?.privateDisplay }?.show(shown)
        if (shown && !panelCovered) privateLit = true // new on top: the hold's next look says if not
        if (!shown) privateAppHolds = false
        if (shown != panelCovered) {
            panelCovered = shown
            tellPanelCovered()
        }
    }

    @Volatile private var panelCovered = false

    /** What [panelCovered] says, to the panel through the app, in order, off the caller's thread. */
    private fun tellPanelCovered() {
        runCatching {
            pokeWorker.execute {
                val ev = events ?: return@execute
                runCatching { ev.onPanelCovered(panelCovered) }.onFailure { Log.w(TAG, "portal: the panel not told it is covered: ${it.message}") }
            }
        }
    }

    /**
     * [pkg] onto [pd], started there — `am start --display`, no front in it — and shown under a
     * cover of the rear as a launch on the rear is. As there, whatever is on the rear goes on
     * until the new one has started and settled, on its display, out of sight; then the cover, the
     * old one leaving, the layer shown. A task gone within two seconds is tried once more; a start
     * that gave no task is tried once through the front (HyperOS has been seen to abort starts
     * under the keyguard, [show]). [pd] is this function's until it is the guest's. Under [placing].
     */
    private fun launchOnPrivate(
        pkg: String,
        component: String,
        displayId: Int,
        pd: PrivateDisplay,
        carried: GuestCover? = null,
        lockRetried: Boolean = false,
        openFromIcon: android.graphics.RectF? = null,
        openSheetSession: Long = -1L,
        openOverlayToken: Int = -1,
        launchSeqId: Long = -1L,
    ): Boolean {
        fun aborted() = (launchSeqId >= 0L && launchSeqId != launchSeq) ||
            (openOverlayToken >= 0 && iconOpen.isOpenInterrupted(openOverlayToken))
        var pdAdopted = false
        var releaseDeferred = false
        fun deferDropInterrupted(landedNow: Boolean, launchedTask: Int) {
            if (!landedNow) {
                // `pd` was never assigned to `privateDisplay`: ALWAYS release it unconditionally so
                // rapid Vivo multi-tap switches can NEVER leak VirtualDisplays or portal-app layers!
                if (openOverlayToken >= 0 && iconOpen.isClosingActive()) {
                    releaseDeferred = true
                    iconOpen.runAfterClose(openOverlayToken) { pd.release() }
                } else {
                    pd.release()
                }
                return
            }
            if (openOverlayToken >= 0) {
                val interruptedByUser = iconOpen.isOpenInterrupted(openOverlayToken)
                val superseded = launchSeqId >= 0L && launchSeq != launchSeqId && !interruptedByUser
                if (superseded) return
                val expectedSeq = if (interruptedByUser) interruptCommitSeq else if (launchSeqId >= 0L) launchSeqId else launchSeq
                if (expectedSeq <= 0L) return
                iconOpen.runAfterClose(openOverlayToken) {
                    synchronized(placing) {
                        // Only release/drop if the user hasn't already started another launch!
                        if (launchSeq != expectedSeq) return@synchronized
                        if (guest?.task == launchedTask) {
                            // PrivateDisplay never replaced the panel on Display 1, so dropGuest without
                            // show(lastPayload) avoids any Display-1 ActivityTaskManager stall!
                            dropGuest("open interrupted by user close")
                        }
                    }
                }
            } else {
                dropGuest("open interrupted by user close")
            }
        }
        val old = guest
        var landed = false
        var useIconOverlay = false
        try {
        if (aborted()) {
            Log.i(TAG, "portal: $pkg open interrupted before start — releasing display")
            deferDropInterrupted(landedNow = false, launchedTask = -1)
            return false
        }
        repeat(2) { attempt ->
            val task = startOnPrivate(component, pkg, pd.displayId, throughFront = attempt > 0)
            if (task == null) {
                if (attempt == 0) { Log.i(TAG, "portal: $pkg gave no task on display ${pd.displayId} — through the front"); return@repeat }
                if (openOverlayToken >= 0 && !iconOpen.isOpenInterrupted(openOverlayToken)) iconOpen.cancel(openOverlayToken)
                if (!landed) {
                    // Nothing on the rear has changed: what was there stays.
                    pd.release()
                    Log.w(TAG, "portal: $pkg never started on a private display")
                    if (lockRetried && old == null) endGuest("never started")
                } else endGuest("never started")
                return false
            }
            if (aborted()) {
                Log.i(TAG, "portal: $pkg open interrupted mid-flight before landing — releasing display")
                deferDropInterrupted(landedNow = landed, launchedTask = task)
                return false
            }
            val iconOpenActive = !landed && !dozing && carried == null && openOverlayToken >= 0 &&
                openSheetSession >= 0L && sheetUp && sheetSession == openSheetSession &&
                !aborted()
            if (!iconOpenActive && openOverlayToken >= 0) {
                if (!aborted()) {
                    iconOpen.cancel(openOverlayToken)
                    synchronized(sheetLock) { if (sheetUp && sheetSession == openSheetSession) sheetDown() }
                }
            }
            val cover = if (!landed && !dozing && !iconOpenActive) carried ?: coverRear(displayId) else null
            if (!landed) {
                landed = true
                if (old != null) {
                    if (old.onPrivate && old.privateDisplay == hiddenLaunchDisplayId) {
                        // Aborted never-revealed launch from rapid multi-tap/interrupt: destroy cleanly without moving to front!
                        closePrivate("${old.pkg} superseded mid-open")
                    } else {
                        moveToDisplay(old.task, 0); shapeForFront(old.task)
                        if (old.onPrivate) closePrivate("${old.pkg} went to the front")
                    }
                }
                privateDisplay = pd
                pdAdopted = true
                useIconOverlay = iconOpenActive
            }
            // Keep pd.layer hidden behind the drawer until the full-screen open card actually locks for reveal,
            // so the drawer's live blur ALWAYS shows the user's selected screen even during rapid spam open/close!
            hiddenLaunchDisplayId = if (useIconOverlay) pd.displayId else -1
            // On top from here: the layer shows, under the cover or under the Z_CLOSE icon morph overlay.
            guest = Guest(pkg, task, onTop = true, landed = true, privateDisplay = pd.displayId, lockRetried = lockRetried, wide = pd.wide)
            syncDensity("$pkg is landing")
            wake(displayId)
            val startedAt = android.os.SystemClock.uptimeMillis()
            val area = pd.rotation.displayBounds
            if (useIconOverlay) {
                useIconOverlay = false
                awaitDrawn(pkg, task, pd.displayId, area) { aborted() }
                if (aborted()) {
                    Log.i(TAG, "portal: $pkg open interrupted while drawing — deferring cleanup")
                    deferDropInterrupted(landedNow = true, launchedTask = task)
                    return false
                }
                // Attach live mid-flight only when the app covers the full screen (matching the full-screen open card);
                // confined apps stay aside the cameras cleanly under the full-screen card and crossfade in at rest.
                val attachedLive = pd.wide && openFromIcon != null && iconOpen.attachLive(openOverlayToken, pd, openFromIcon)
                val expandedOk = iconOpen.awaitExpanded(openOverlayToken)
                if (!expandedOk || aborted()) {
                    Log.i(TAG, "portal: $pkg open interrupted by user close — deferring cleanup")
                    deferDropInterrupted(landedNow = true, launchedTask = task)
                    return false
                }
                val revealed = synchronized(sheetLock) {
                    if (aborted() || !iconOpen.tryBeginReveal(openOverlayToken)) {
                        false
                    } else {
                        // Lock reveal, uncover pd.layer, and shut drawer atomically under ONE sheetLock -> 0ms dead window!
                        if (hiddenLaunchDisplayId == pd.displayId) {
                            hiddenLaunchDisplayId = -1
                            syncPrivate()
                        }
                        if (sheetUp && sheetSession == openSheetSession) {
                            afterShut = {
                                stripFor()
                                if (attachedLive) pd.finishOpenToAppLayer()
                                iconOpen.reveal(openOverlayToken)
                            }
                            sheetDown(forReveal = true)
                        } else {
                            stripFor()
                            if (attachedLive) pd.finishOpenToAppLayer()
                            iconOpen.reveal(openOverlayToken)
                        }
                        true
                    }
                }
                if (!revealed) {
                    Log.i(TAG, "portal: $pkg open interrupted right before reveal — deferring cleanup")
                    deferDropInterrupted(landedNow = true, launchedTask = task)
                    return false
                }
                syncSheetGuest()
            } else {
                if (cover == null) { awaitDrawn(pkg, task, pd.displayId, area); syncAppRect("it drew"); chromeShow() }
                syncSheetGuest()
                if (cover != null) {
                    reveal(cover, pkg, displayId, { stripFor() }) { drawnOn(pkg, task, pd.displayId, area) }
                    if (guest?.let { it.task == task && it.onTop } == true) chromeShow()
                }
            }
            // Release launch curtain as soon as the app draws on its private display instead of holding through the 2s surviveWait.
            releaseCurtain()
            if (!surviveWait(startedAt, task)) return true
            if (GuestTask.byId(exec("am stack list"), task)?.display == pd.displayId) {
                Log.i(TAG, "portal: $pkg is the guest on private display ${pd.displayId}, task $task")
                guestPlaced(displayId)
                return true
            }
            if (PortalAction.vanished(closedByUser = backedTask == task) == PortalAction.Vanished.OVER) {
                Log.i(TAG, "portal: $pkg's task $task closed on a Back in its survive wait — not relaunched")
                if (dozing) dropGuest("its task closed on Back") else endGuest("its task closed on Back")
                return false
            }
            chromeHide()
            guest = Guest(pkg, task, onTop = false, privateDisplay = pd.displayId, lockRetried = lockRetried, wide = pd.wide)
            syncSheetGuest()
            Log.w(TAG, "portal: $pkg's task $task did not survive on display ${pd.displayId}, read on ${GuestTask.byId(exec("am stack list"), task)?.display} (try ${attempt + 1})")
        }
        // Two starts that gave a task and did not last, or one of each: the guest's to end.
        if (landed) endGuest(if (lockRetried) "never started" else "did not stay on its display") else pd.release()
        return false
        } finally {
            // Hard guarantee: an unadopted local PrivateDisplay can NEVER leak on any early exit or exception!
            if (!pdAdopted && !releaseDeferred) pd.release()
        }
    }

    /**
     * [component] started on [display], and its task once its top activity has held still, as
     * [startSettled]; null when none shows soon ([PRIVATE_NO_TASK_MS]; started through the front,
     * GUEST_SETTLE_LIMIT_MS). One found elsewhere (the app open on the front, a start refused its
     * display) is moved there.
     */
    private fun startOnPrivate(component: String, pkg: String, display: Int, throughFront: Boolean): Int? {
        RearKeyboard.showOn(display)
        exec(if (throughFront) "am start --display 0 -n ${shellQuote(component)}" else "am start $NO_SLIDE --display $display -n ${shellQuote(component)}")
        val settle = GuestTask.Settle()
        val began = android.os.SystemClock.uptimeMillis()
        var seen: GuestTask.Entry? = null
        while (true) {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - began >= GUEST_SETTLE_LIMIT_MS) break
            val mine = GuestTask.entries(exec("am stack list")).filter { it.pkg == pkg }
            seen = mine.firstOrNull { it.display == display } ?: mine.firstOrNull()
            if (seen == null && !throughFront && now - began >= PRIVATE_NO_TASK_MS) return null
            // On its own display already: nothing is moved, so nothing waits for it to hold
            // still. A trampoline's next activity opens on the display of the one that started
            // it, and the reveal waits for the app's own drawn frame anyway. The settle (a whole
            // second of the same top) was most of an open's wait (2026-11-09). One seen elsewhere
            // is moved, and a move does want the app it moves to have settled.
            if (seen != null && seen.display == display) break
            if (seen != null && settle.feed(seen.top, now)) break
            Thread.sleep(START_POLL_MS)
        }
        val entry = seen ?: return null
        if (entry.display != display) {
            Log.i(TAG, "portal: $pkg's task ${entry.task} is on display ${entry.display} — moving it to its own")
            if (!moveToDisplay(entry.task, display)) return null
        }
        return entry.task
    }

    /** [g], already on its private display, asked for again: to the front of it, and on top. Under [placing]. */
    private fun openAgainOnPrivate(g: Guest, component: String, displayId: Int): Boolean {
        exec("am start $NO_SLIDE --display ${g.privateDisplay} -n ${shellQuote(component)}")
        if (!g.onTop) guestOnTopAgain(g, "opened again")
        wake(displayId)
        return true
    }

    /**
     * "Keep right of the cameras" changed for the guest: it ends where it is, and the launch that
     * follows starts it in its new place. Its task goes as a swipe from recents takes it (`am
     * stack remove`, as the camera's: the activity destroyed, a warm process left), not moved:
     * a move to the other display has to go through the front (seen there by anyone looking), and
     * it is `am start` on these that has been proven. The app's own saved state is what it comes
     * back with. Under [placing].
     */
    private fun endForRelaunch(g: Guest, kill: Boolean = false) {
        Log.i(TAG, "portal: ${g.pkg} relaunching, " + when {
            kill -> "process and all, for its new size"
            g.keptRight -> "from right of the cameras to the whole rear"
            else -> "from the whole rear to right of the cameras"
        })
        exec("am stack remove ${g.task}")
        for (i in 0 until RELAUNCH_POLLS) {
            if (GuestTask.byId(exec("am stack list"), g.task) == null) break
            Thread.sleep(RELAUNCH_POLL_MS)
        }
        if (kill) endProcess(g.pkg)
        dropGuest("relaunching in its new place")
    }

    // -- sizes read at start --------------------------------------------------------------
    //
    // Some apps take their size once, as their process starts, from the display it starts for:
    // TikTok scales its whole design to that width (ByteDance's screen adaptation). Started on
    // the front, it kept the front's 1220 px on the back, its bar a quarter of the height at any
    // DPI; started on the back, it fitted (the owner, 2026-11-08). So an app is started on the
    // back by us, fresh: one whose process we did not start here is ended first ([freshen]), and
    // a new DPI or width restarts it ([restartGuest]). Ended as Recents ends an app, never
    // force-stopped (that would stop its notifications until it is opened again).

    /** The process each app had when we last started it on the back. Under [placing]. */
    private val startedPids = HashMap<String, Int>()

    /** The app being restarted for a new size ([restartGuest]): its launch ends it first. Under [placing]. */
    private var restartFor: String? = null

    /** Restart the guest for its size, once the sheet is down: set on the back. Under [sheetLock]. */
    private var restartAfterSheet: String? = null

    private fun pidOf(pkg: String): Int? = exec("pidof $pkg").trim().split(' ').firstOrNull()?.toIntOrNull()

    /** [pkg]'s process, started on the back now: remembered, so it is not ended next time. Under [placing]. */
    private fun startedHere(pkg: String) {
        pidOf(pkg)?.let { startedPids[pkg] = it } ?: startedPids.remove(pkg)
    }

    /**
     * [pkg]'s process ended if it is alive and not one we started on the back: its tasks removed
     * (out of Recents, as a swipe there), then whatever is left in the background. Under [placing].
     */
    private fun freshen(pkg: String) {
        val pid = pidOf(pkg) ?: return
        if (startedPids[pkg] == pid) return
        Log.i(TAG, "portal: $pkg is running from the front (pid $pid) — ended, to start on the back with the back's size")
        GuestTask.entries(exec("am stack list")).filter { it.pkg == pkg }.forEach { exec("am stack remove ${it.task}") }
        endProcess(pkg)
    }

    /**
     * [pkg] ended, services and all (`am stop-app`), and waited for. Not `am kill`: that only ends
     * an idle background process, and TikTok's push services kept its alive, so it came back warm
     * with its old size (2026-11-08). Not `am force-stop` either: stop-app leaves its alarms and
     * jobs, so it is not left silent. Under [placing].
     */
    private fun endProcess(pkg: String) {
        startedPids.remove(pkg)
        exec("am stop-app $pkg")
        for (i in 0 until RELAUNCH_POLLS) {
            if (pidOf(pkg) == null) return
            Thread.sleep(RELAUNCH_POLL_MS)
        }
        Log.w(TAG, "portal: $pkg still running after stop-app — it keeps the size it started with")
    }

    /**
     * [pkg], just closed, ended (`am stop-app`) on the worker, not waited for: unless it has been
     * opened again since, on the back, by then — that one is not ended. Any thread.
     */
    private fun stopAfterClose(pkg: String, removeTask: Int = -1) {
        runCatching {
            modeWorker.execute {
                synchronized(placing) {
                    if (guest?.pkg == pkg) { Log.i(TAG, "portal: $pkg opened again before its stop — left running"); return@synchronized }
                    startedPids.remove(pkg)
                    if (removeTask >= 0) exec("am stack remove $removeTask; am stop-app $pkg")
                    else exec("am stop-app $pkg")
                }
            }
        }.onFailure { Log.w(TAG, "portal: stop after close not queued: ${it.message}") }
    }

    /** The guest [pkg] restarted fresh on the back, for a new DPI or width. Off the caller's thread. Any thread. */
    private fun restartGuest(pkg: String, why: String) {
        runCatching {
            modeWorker.execute {
                synchronized(placing) {
                    guest?.takeIf { it.pkg == pkg && it.placed } ?: return@synchronized
                    Log.i(TAG, "portal: $pkg restarting — $why")
                    restartFor = pkg
                    try { launchGuest(pkg, rearDisplay()) } finally { restartFor = null }
                }
            }
        }.onFailure { Log.w(TAG, "portal: restart not queued: ${it.message}") }
    }

    /**
     * The guest moved to where the config says, if that is not where it is. A launch's lock, so
     * nothing races it. Under [placing].
     */
    private fun relaunchIfMoved(why: String) {
        val g = guest?.takeIf { it.placed } ?: return
        if (g.keptRight == keepsRight(g)) return
        Log.i(TAG, "portal: ${g.pkg} — $why")
        launchGuest(g.pkg, rearDisplay())
    }

    private fun defaultKeptRight(pkg: String): Boolean = pkg !in DEFAULT_WHOLE_REAR && pkg !in wholeAnyway

    /** Whether [g] is to be right of the cameras: default for all apps unless excluded or explicitly switched off. */
    private fun keepsRight(g: Guest): Boolean =
        g.lockRetried || g.pkg in portalConfined || g.pkg in letterboxed || defaultKeptRight(g.pkg)

    /**
     * Apps seen letterboxed under the lenses over the whole rear (GuestShape.letterboxedUnderLenses):
     * right of the cameras from then on, in this process — until somebody switches "Keep right
     * of the cameras" off for one, which the sheet shows on for them ([wantedWhole]).
     */
    private val letterboxed: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * Apps somebody put on the whole rear by switching "Keep right of the cameras" off: the
     * letterbox check got them wrong, or they would rather see it, so it leaves them there.
     */
    private val wholeAnyway: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** [pkg] switched off: on the whole rear, and kept there. */
    private fun wantedWhole(pkg: String) {
        letterboxed.remove(pkg)
        wholeAnyway.add(pkg)
    }

    /** The next launch is somebody having turned the switch off for the whole rear. Under [placing]. */
    private var wholeRearAsked = false

    /** [relaunchIfMoved] off the caller's thread. */
    private fun relaunchLater(why: String) {
        runCatching { modeWorker.execute { synchronized(placing) { relaunchIfMoved(why) } } }
            .onFailure { Log.w(TAG, "portal: relaunch not queued: ${it.message}") }
    }

    /**
     * Whether a finger now is the private guest's: it is up, the rear is lit, the sheet and the
     * control centre are shut. Read at every frame, on the reader, off every lock ("never block
     * the reader"), after EdgeGestures has had the same frame: a pull claimed by it has just made
     * this false (TouchForward then cancels).
     */
    private fun forwardOpen(fromSidebar: Boolean = false): Boolean {
        val g = guestRef.get() ?: return false
        return (!panelAod || g.onTop) && g.onPrivate && g.onTop && privateLit && !pocketed &&
            !sheetUp && !controlCenter.isUp && !notices.isUp && !notices.bannerTouchActive &&
            !lockVeiled && !pillOwns && !binOwns && (fromSidebar || !backChevron.blocksForward())
    }

    /**
     * The guest's app keeps its private display's screen on, as the keep-alive's tick last read it
     * (a video playing): the hold follows it (GuestHold). A dump, so on the tick alone, every six
     * seconds and only over a lit back: never on a touch.
     */
    @Volatile private var privateAppHolds = false
    @Volatile private var rearGuestHolds = false

    private fun readRearGuestHold(displayId: Int) {
        val holds = WakeLockDump.keepsScreenOn(exec("dumpsys power | sed -n '/^Wake Locks:/,/^\$/p'"), displayId)
        rearGuestHolds = holds
        if (holds) syncGuestHold()
    }

    private fun readPrivateAppHold(g: Guest) {
        val holds = WakeLockDump.keepsScreenOn(exec("dumpsys power | sed -n '/^Wake Locks:/,/^\$/p'"), g.privateDisplay)
        if (holds != privateAppHolds) Log.i(TAG, "portal: ${g.pkg} ${if (holds) "keeps its screen on — the back held with it" else "no longer keeps its screen on"}")
        privateAppHolds = holds
        // Each look that hears it is a touch to the hold, so it hears every tick.
        if (holds) syncGuestHold()
    }

    /** The rear as the hold last read it, for [forwardOpen]: dark, a finger waking it is nobody's. */
    @Volatile private var privateLit = true

    /** The touch reader's forwarder, for [syncPrivate] to say where the guest's display starts. */
    @Volatile private var touchForward: TouchForward? = null

    /** Off the reader. */
    private fun forwardOut(out: List<TouchForward.Out>) {
        if (out.isNotEmpty()) privateDisplay?.forward(out)
    }

    /**
     * One more thing kept for what is on top of the rear, one tick: a private guest asked after by
     * its own things (GuestGate.tickPrivate). True when that was all, false for the usual recovery
     * below. From the keep-alive, off [placing] as it is for a guest on the rear.
     */
    private fun privateTick(g: Guest, displayId: Int): Boolean {
        val list = GuestTask.entries(exec("am stack list"))
        val entry = list.firstOrNull { it.task == g.task }
        val rearTask = list.firstOrNull { it.display == displayId }
        val lit = rearLit(displayId) == true
        lockTick(g, lit)
        val tick = GuestGate.tickPrivate(
            alive = entry != null,
            onDisplay = entry?.display == g.privateDisplay,
            layer = privateDisplay?.displayId == g.privateDisplay,
            onTop = g.onTop,
            rearLit = lit,
            // Listed but not shown is nothing over the panel: a task the panel has been put over.
            rearTask = rearTask?.takeIf { it.visible != false }?.pkg,
            ours = PKG,
        )
        if (!g.placed && tick != GuestGate.Tick.GUEST_GONE) return true
        when (tick) {
            GuestGate.Tick.GUEST_ON_TOP -> {
                syncDensity("${g.pkg} is on top")
                if (lit) {
                    syncAppRect("the keep-alive saw it")
                    if (guest?.let { it.task == g.task && it.onTop } == true) chromeShow()
                    readPrivateAppHold(g)
                } else {
                    privateAppHolds = false
                    // Nothing to see: no frame drawing to it, no sheet left up. The layer and the
                    // app stay as they are, and come back with the light (the hold's look).
                    chromeHide()
                    closeSheetNow("the rear is dark")
                }
                return true
            }
            GuestGate.Tick.GUEST_BEHIND -> {
                syncDensity("${g.pkg} is behind")
                chromeHide()
                if (rearTask?.pkg == PKG) {
                    val launch = cameraLaunchedAt
                    if (cameraLaunched && cameraWasOnTop) closeCamera(launch) else forgetUnseenCamera(launch)
                }
                if (!lit) closeSheetNow("the rear is dark")
                // No task on the rear at all: the panel is gone. Recovered as it would be.
                return rearTask != null
            }
            GuestGate.Tick.GUEST_GONE -> {
                synchronized(placing) {
                    val now = guest?.takeIf { it.task == g.task && it.onPrivate } ?: return true
                    // Read again under the lock: a launch may have just made them.
                    val at = GuestTask.byId(exec("am stack list"), now.task)?.display
                    if (at != now.privateDisplay || privateDisplay?.displayId != now.privateDisplay) {
                        // Where it was read, for the day it reads wrong: `am stack list` is the only word on it.
                        val read = "its task read on display $at, not ${now.privateDisplay}"
                        if (rearLit(displayId) == true) endGuest(read) else dropGuest("$read, the rear dark")
                    }
                }
                return true
            }
            GuestGate.Tick.USUAL -> {
                // What it was hiding has the rear: the guest behind, Resume on the sheet, and the
                // panel re-placed over that as for any other guest.
                Log.i(TAG, "portal: ${rearTask?.pkg} has the rear — ${g.pkg}'s layer down")
                if (markOnTop(g.task, false)) syncSheetGuest()
                chromeHide()
                return dozing
            }
            GuestGate.Tick.GUEST_EXPOSED -> return true // never for one on a private display
        }
    }

    /**
     * One thread for the relaunches asked for off [placing], a payload's camera-area change on
     * update()'s binder thread: each run under [placing], never holding up the thread that asked.
     */
    private val modeWorker by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { r -> guardedThread("portal-mode", r) }
    }

    /**
     * What a full-screen guest's shaping is tried for: its task and the density it is shown at.
     * Given up on one of these ([driftTries]), it is tried again only when one of them changes.
     */
    private data class PlaceKey(val task: Int, val dpi: Int?)

    private fun placeKey(task: Int, pkg: String) = PlaceKey(task, RearDensity.target(pkg, true, portalDpi))

    /** The keep-alive's reshapes of a guest whose bounds drifted: [PLACE_TRIES] ticks running, then left. */
    private val driftTries = GuestShape.GiveUp<PlaceKey>(PLACE_TRIES)

    /**
     * [task] ([pkg]'s, on the rear) given the whole display: TaskShaper's transaction, else `am
     * task resize`, which only a multi-window task takes. One transaction; from anywhere.
     */
    private fun shapeGuest(task: Int, pkg: String, why: String) {
        val b = GuestShape.full(geometry)
        val how = when {
            TaskShaper.apply(task, GuestShape.FULLSCREEN, null) -> "transaction"
            resizeFallback(task, b.left, b.top, b.right, b.bottom) -> "am task resize"
            else -> { Log.w(TAG, "portal: $pkg (task $task) not shaped — the task shaper refused it — $why"); return }
        }
        Log.i(TAG, "portal: $pkg (task $task) on the whole rear, by $how — $why")
    }

    private val noRestrictWorker by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { r -> guardedThread("portal-no-restrict", r) }
    }

    /**
     * The guest on the list of apps HyperOS's freezer leaves alone, for as long as it is on the
     * back, and what we added off it again: see [NoRestrictList]. Reads the list afresh each
     * time, so it is only ever called "has anything changed", from the guest changing and from
     * the service starting, which cleans up after one that died with a guest up. Our marker is
     * written before an app goes on the list and cleared after it comes off, so a death at any
     * point leaves something the next look can clean.
     */
    private fun syncNoRestrict() {
        runCatching {
            noRestrictWorker.execute { runSyncNoRestrict() }
        }.onFailure { Log.w(TAG, "portal: the freezer's list not looked at: ${it.message}") }
    }

    private fun runSyncNoRestrict() {
        runCatching {
            val raw = exec("settings get system $NO_RESTRICT_SETTING").trim()
            val ours = NoRestrictList.parse(exec("settings get global $NO_RESTRICT_MARKER"))
            val step = NoRestrictList.step(raw, ours, guest?.pkg?.takeIf { PACKAGE_NAME.matches(it) })
            val union = (ours + step.ours).distinct()
            if (union != ours) exec("settings put global $NO_RESTRICT_MARKER ${NoRestrictList.marker(union)}")
            step.list?.let {
                exec("settings put system $NO_RESTRICT_SETTING ${shellQuote(it)}")
                Log.i(TAG, "portal: the freezer's list: ${step.ours.ifEmpty { "nothing of ours" }} on it now, of what we added")
            }
            if (step.ours != union) {
                if (step.ours.isEmpty()) exec("settings delete global $NO_RESTRICT_MARKER")
                else exec("settings put global $NO_RESTRICT_MARKER ${NoRestrictList.marker(step.ours)}")
            }
        }.onFailure { Log.w(TAG, "portal: the freezer's list not looked at: ${it.message}") }
    }

    /** Until [pkg]'s [task] has drawn on [displayId] within [size], or GuestReveal.MAX_WAIT_MS. */
    private fun awaitDrawn(
        pkg: String,
        task: Int,
        displayId: Int,
        size: GuestShape.Bounds = GuestShape.full(geometry),
        abort: () -> Boolean = { false },
    ) {
        val until = android.os.SystemClock.uptimeMillis() + GuestReveal.MAX_WAIT_MS
        while (android.os.SystemClock.uptimeMillis() < until) {
            if (abort()) return
            if (drawnOn(pkg, task, displayId, size)) return
            Thread.sleep(DRAWN_POLL_MS)
        }
    }

    /**
     * [task], leaving the rear for the front, made an ordinary fullscreen task again: left in
     * multi-window by anything it would keep the rear's bounds there, and the app's next launch
     * would reuse it so. Else, sized to the front's whole screen.
     */
    private fun shapeForFront(task: Int) {
        if (TaskShaper.apply(task, GuestShape.FULLSCREEN, null) || TaskShaper.available) return
        val size = runCatching {
            android.graphics.Point().also { p ->
                @Suppress("DEPRECATION")
                context?.getSystemService(android.hardware.display.DisplayManager::class.java)?.getDisplay(0)?.getRealSize(p)
            }
        }.getOrNull()?.takeIf { it.x > 0 && it.y > 0 } ?: return
        resizeFallback(task, 0, 0, size.x, size.y)
    }

    @Volatile private var resizeFallbackLogged = false

    /**
     * `am task resize` [task] to these bounds, only where there is no TaskShaper on this
     * firmware at all (logged once): where there is one and it refused, a resize would be
     * refused too (no such task) or undo nothing it could not. Only a multi-window task takes
     * it. True when it was sent.
     */
    private fun resizeFallback(task: Int, left: Int, top: Int, right: Int, bottom: Int): Boolean {
        if (TaskShaper.available) return false
        if (!resizeFallbackLogged) {
            resizeFallbackLogged = true
            Log.i(TAG, "portal: no task shaper on this firmware — guests shaped with am task resize")
        }
        exec("am task resize $task $left $top $right $bottom")
        return true
    }

    /**
     * The camera strip as a guest arrives, before its reveal so it is there when the cover slides:
     * up in the guest's edge colour when it is on a private display, else down.
     */
    private fun stripFor() {
        syncAppRect("it drew")
        strip.follow(privateApp)
        syncStrip()
    }

    /**
     * The colour of a private guest's left edge (StripColor.sample) for the camera strip: a capture
     * of the app's own layer (RearCapture.layer, the spike's way), no window manager in it and
     * nothing of ours to leave out of it, its pixels in sRGB, one colour picked (StripColor) — or
     * black: secure content (it comes back black), a busy edge, a capture that failed. Null with no
     * such guest: the strip keeps what it has.
     */
    private fun stripColor(): Int? {
        val pd = privateDisplay?.takeIf { !it.wide } ?: return null
        return runCatching {
            val at = StripColor.sample(geometry, privateApp ?: pd.area, pd.area.left)
            val src = pd.rotation.source(at)
            val crop = android.graphics.Rect(src.left, src.top, src.right, src.bottom)
            // A quarter of the rows: the edge's colour does not need every one, and fewer cost less.
            // Its layer held for the capture (ShellLayer.lease): a close may let it go at any moment.
            val shot = ShellLayer.lease(listOf(pd.layer)) { live ->
                live.firstOrNull()?.let { RearCapture.layer(it, crop, if (pd.rotation.sideways) 1f else STRIP_SAMPLE_SCALE) }
            } ?: return@runCatching BLACK
            try {
                if (shot.secure) return@runCatching BLACK
                val hw = android.graphics.Bitmap.wrapHardwareBuffer(shot.buffer, shot.space) ?: return@runCatching BLACK
                val bmp = hw.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                hw.recycle()
                val w = if (pd.rotation.sideways) bmp.width else minOf(StripColor.SAMPLE_W, bmp.width)
                val srgb = android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)
                val px = IntArray(w * bmp.height) { i ->
                    bmp.getColor(i % w, i / w).convert(srgb).toArgb()
                }
                bmp.recycle()
                StripColor.pick(px)
            } finally {
                runCatching { shot.buffer.close() }
            }
        }.getOrDefault(BLACK)
    }

    /**
     * Where a keyboard starts on a guest kept right of the cameras, for the strip to leave it be
     * (CameraStrip): a thin column of a bar beside a narrow app off its layer (StripColor.keyboardProbe),
     * read as StripColor.keyboardTop. -1 with none, or no bar to look in; null when unread.
     */
    @Volatile private var keyboardLogs = 0

    private fun keyboardTop(): Int? {
        val pd = privateDisplay?.takeIf { !it.wide } ?: return null
        // The keyboard no longer aligns with the bottom edge in a rotated app.
        if (pd.rotation.turns != 0) return -1
        val probe = StripColor.keyboardProbe(geometry, privateApp ?: pd.area, pd.area) ?: return -1
        return runCatching {
            val crop = android.graphics.Rect(probe.left, probe.top + pd.rotation.hidden, probe.right, probe.bottom + pd.rotation.hidden)
            val shot = ShellLayer.lease(listOf(pd.layer)) { live ->
                live.firstOrNull()?.let { RearCapture.layer(it, crop, KEYBOARD_SCALE) }
            } ?: return@runCatching null
            try {
                if (shot.secure) return@runCatching null
                val hw = android.graphics.Bitmap.wrapHardwareBuffer(shot.buffer, shot.space) ?: return@runCatching null
                val bmp = hw.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                hw.recycle()
                val column = IntArray(bmp.height) { bmp.getPixel(0, it) }
                val scale = bmp.height / probe.height.toFloat()
                bmp.recycle()
                if (BuildConfig.DEBUG && keyboardLogs++ % 25 == 0) Log.i(TAG, "keyboard probe $probe, ${column.size} rows at $scale: " +
                    column.toList().chunked(column.size / 8 + 1).joinToString(" ") { c -> Integer.toHexString(c.last()) })
                StripColor.keyboardTop(column, scale) ?: -1
            } finally {
                runCatching { shot.buffer.close() }
            }
        }.onFailure { Log.w(TAG, "keyboard probe failed: ${(it.cause ?: it).message}") }.getOrNull()
    }

    /** The rear by the `screencap` command, for a cover where the in-process capture is missing; null if it cannot be had. */
    private fun screencapRear(): android.graphics.Bitmap? {
        val id = rearPhysicalId() ?: return null // without -d it would be the FRONT screen
        val p = ProcessBuilder("screencap", "-p", "-d", id).redirectErrorStream(true).start()
        return try {
            p.inputStream.use { android.graphics.BitmapFactory.decodeStream(it) }
        } finally {
            runCatching {
                if (!p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                    p.destroyForcibly()
                }
            }
            p.destroy()
        }
    }

    /**
     * [pkg]'s [task] has an app window drawn on [displayId] within [size] — the whole rear, or a
     * private display's (GuestDrawn).
     */
    private fun drawnOn(pkg: String, task: Int, displayId: Int, size: GuestShape.Bounds = GuestShape.full(geometry)) =
        task > 0 && GuestDrawn.drawn(exec("dumpsys window $pkg"), task, displayId, size.width, size.height)

    /**
     * [cover] off the rear once [drawn] says [what] — the app now on top — has drawn there,
     * asked as fast as it answers, or GuestReveal.MAX_WAIT_MS has gone by without a sign of
     * it: slid left and faded on GuestReveal's curve, a transaction a frame at [displayId]'s
     * rate, then removed. On the caller's thread, under [placing].
     */
    private fun reveal(cover: GuestCover, what: String, displayId: Int, onDrawn: () -> Unit = {}, drawn: () -> Boolean) {
        val coveredAt = android.os.SystemClock.uptimeMillis()
        val r = GuestReveal(coveredAt)
        // Blurred and dimmed over all of it (GuestCurtain): the cover is a still picture, and
        // without this the rear looked frozen until it went. Every change made under a cover
        // comes through here — a launch, the tile, Panel, Front, Close, Resume.
        runCatching { curtain.rise() }
        try {
            var seen = false
            while (r.waiting(android.os.SystemClock.uptimeMillis())) {
                if (drawn()) { seen = true; break }
                Thread.sleep(DRAWN_POLL_MS)
            }
            // Whatever goes with the new top before it is seen (the camera strip), still covered.
            runCatching { onDrawn() }.onFailure { Log.w(TAG, "portal: before the reveal: $it", it) }
            // The slide from now, after that, so it never starts part-way.
            val now = android.os.SystemClock.uptimeMillis()
            r.drawn(now)
            if (seen) Log.i(TAG, "portal: $what drew on the rear ${now - coveredAt} ms after the change — revealing")
            else Log.w(TAG, "portal: no sign of $what drawing on the rear in ${GuestReveal.MAX_WAIT_MS} ms — revealing anyway")
            val frameMs = frameMsOf(displayId)
            while (true) {
                val f = r.at(android.os.SystemClock.uptimeMillis(), geometry.widthPx.toFloat())
                cover.place(f.dx, f.alpha)
                if (r.phase == GuestReveal.Phase.DONE) break
                Thread.sleep(frameMs)
            }
        } finally {
            // Interrupted or not, a cover is never left over the rear.
            cover.remove()
            runCatching { curtain.fall() }
        }
    }

    /**
     * A change of what is on top of the rear, made under a cover (GuestCover) of the rear as
     * it shows now and revealed as a launch is: [change] runs underneath, and if it changed
     * something (true), the cover slides away once [drawn] says [what] — the new top — has
     * drawn; if it did not, the cover simply goes, since the rear is as it was. No cover on
     * a rear asleep, or where there can be none: [change] alone. The sheet is down already
     * (a choice runs once it has ended), so it is not in the picture; the frame is left out
     * where it can be, and fades as the change has it. Under [placing].
     */
    private fun covered(what: String, drawn: () -> Boolean, onDrawn: () -> Unit = {}, change: () -> Boolean): Boolean {
        val display = rearDisplay()
        val cover = if (!dozing) coverRear(display) else null
        // Keep the rear lit across the handoff: letting the guest hold go before the panel is
        // uncovered lets MIUI's own timeout cut the display to dark in that gap.
        val holding = !dozing && rearLit(display) == true && handoffLock.acquire(display)
        try {
            val changed = try { change() } catch (e: Throwable) { cover?.remove(); throw e }
            if (cover != null) {
                if (changed) reveal(cover, what, display, onDrawn, drawn) else cover.remove()
            } else if (changed) onDrawn()
            return changed
        } finally {
            if (holding) handoffLock.release()
        }
    }

    /** Our panel is what the rear composes on top (over [g]), and has drawn there at its size. */
    private fun panelShown(g: Guest): Boolean =
        rearTop(g) == PKG && drawnOn(PKG, taskId(), rearDisplay())

    /** One frame of [displayId] in ms, from its refresh rate; 60 Hz's when it does not say. */
    private fun frameMsOf(displayId: Int): Long = runCatching {
        val hz = context?.getSystemService(android.hardware.display.DisplayManager::class.java)?.getDisplay(displayId)?.refreshRate
        if (hz != null && hz >= 24f) Math.round(1000f / hz).toLong().coerceIn(4L, 42L) else 16L
    }.getOrDefault(16L)

    /**
     * Started on the front — by name when [front], else wherever `am start` puts it — and its
     * task once the top activity has held still, or none. [retries]: asked once, as soon as its task
     * is seen to have gone (LockRetry.closedItself), whether that is the end of waiting for it.
     */
    private fun startSettled(component: String, pkg: String, front: Boolean, retries: (Boolean) -> Boolean): Started {
        val out = exec(if (front) "am start --display 0 -n ${shellQuote(component)}" else "am start $NO_SLIDE -n ${shellQuote(component)}")
        val took = !out.contains("Error", ignoreCase = true)
        val settle = GuestTask.Settle()
        val began = android.os.SystemClock.uptimeMillis()
        val until = began + GUEST_SETTLE_LIMIT_MS
        var saw = false
        var lastSeen = began
        var asked = false
        while (android.os.SystemClock.uptimeMillis() < until) {
            val entry = GuestTask.taskOf(exec("am stack list"), pkg)
            val now = android.os.SystemClock.uptimeMillis()
            if (entry != null) {
                saw = true
                lastSeen = now
                if (settle.feed(entry.top, now)) return Started.Task(entry.task)
            } else if (!asked && LockRetry.closedItself(took, saw, now - lastSeen)) {
                asked = true
                if (retries(true)) return Started.ClosedBehindLock
            }
            Thread.sleep(150)
        }
        return GuestTask.taskOf(exec("am stack list"), pkg)?.let { Started.Task(it.task) } ?: Started.Nothing
    }

    /** What a start on the front came to. */
    private sealed interface Started {
        data class Task(val id: Int) : Started
        data object ClosedBehindLock : Started
        data object Nothing : Started
    }

    override fun sendFocusedToBack(displayId: Int): String {
        if (displayId < 0 || placedDisplayId < 0) return sendFocusedToBackNow(displayId)
        return curtained { sendFocusedToBackNow(displayId) }
    }

    private fun sendFocusedToBackNow(displayId: Int): String = synchronized(placing) {
        if (displayId < 0) return@synchronized ""
        // As in launchGuest: without a placed panel no keep-alive would watch the guest.
        if (placedDisplayId < 0) { Log.w(TAG, "portal: no panel placed — not sending to back"); return@synchronized "" }
        val dump = exec("dumpsys window displays | grep -E 'mDisplayId=|mFocusedApp='")
        val pkg = FocusDump.focusedPackage(dump, 0) ?: return@synchronized ""
        val task = FocusDump.focusedTask(dump, 0) ?: return@synchronized ""
        if (!PACKAGE_NAME.matches(pkg) || !GuestTask.sendable(pkg, PKG)) return@synchronized ""
        // The old guest to the front made an ordinary fullscreen task again, as launchGuest and
        // Front send it: left in multi-window it keeps the rear's bounds there.
        guest?.let { old ->
            if (old.task != task) {
                moveToDisplay(old.task, 0); shapeForFront(old.task)
            }
            if (old.onPrivate) closePrivate("${old.pkg} went to the front")
        }
        if (sendToPrivate(pkg, task, displayId, wide = !(pkg in portalConfined || defaultKeptRight(pkg)))) return@synchronized pkg
        guest = Guest(pkg, task, onTop = true)
        syncDensity("$pkg is landing")
        if (!moveToDisplay(task, displayId)) { endGuest("move refused"); return@synchronized "" }
        shapeGuest(task, pkg, "sent to the back")
        wake(displayId)
        guestPlaced(displayId)
        pkg
    }

    /**
     * The focused app's [task], kept right of the cameras, moved to a new private display: not a
     * launch, since it is what the app is showing now that is being sent. False, with no display
     * left over, when it would not go: the tile then puts it on the whole rear, which is where it
     * has always gone. Under [placing].
     */
    private fun sendToPrivate(pkg: String, task: Int, displayId: Int, wide: Boolean): Boolean {
        val pd = openPrivate(pkg, wide) ?: return false
        if (!moveToDisplay(task, pd.displayId) || GuestTask.byId(exec("am stack list"), task)?.display != pd.displayId) {
            Log.w(TAG, "portal: $pkg's task $task would not go to display ${pd.displayId} — the whole rear instead")
            // Off it first, wherever it read: the display takes what is on it when it goes.
            moveToDisplay(task, 0)
            pd.release()
            return false
        }
        privateDisplay = pd
        guest = Guest(pkg, task, onTop = true, privateDisplay = pd.displayId, wide = pd.wide)
        syncDensity("$pkg is landing")
        wake(displayId)
        guestPlaced(displayId)
        appRectSoon("it was sent to the back")
        return true
    }

    /** A guest is on top: the frame, the watcher, and the sheet told. Under [placing]. */
    private fun guestPlaced(displayId: Int) {
        guest = guest?.copy(placed = true)
        syncDensity("${guest?.pkg} is the guest") // already set as it landed; a no-op then
        chromeShow() // already up from the launch's move; a no-op while running
        syncTouchWatch()
        syncSheetGuest()
    }

    /** No guest any more: frame, watcher and the sheet's buttons off. Under [placing]. */
    private fun dropGuest(why: String) {
        Log.i(TAG, "portal: guest over — $why")
        hiddenLaunchDisplayId = -1
        guest = null
        chromeHide()
        closePrivate(why)
        syncDensity("the guest is over")
        // Over the panel the watch goes on (it is for the panel too); dozing, it stops.
        syncTouchWatch()
        syncSheetGuest()
    }

    /** [dropGuest], and the panel back in front. Under [placing]. */
    private fun endGuest(why: String) {
        val token = if (placedDisplayId >= 0) holdAcrossUncover(placedDisplayId) else 0
        try {
            dropGuest(why)
            if (placedDisplayId >= 0) show(lastPayload, placedDisplayId)
        } finally {
            if (token != 0) releaseAfterUncover(token)
        }
    }

    private fun holdAcrossUncover(displayId: Int): Int {
        if (rearLit(displayId) != true || dozing) return 0
        synchronized(closeHoldGuard) {
            if (!closeHold.acquire(displayId)) return 0
            return ++closeHoldGen
        }
    }

    private fun releaseAfterUncover(gen: Int) {
        Thread({
            try { Thread.sleep(300L) } catch (_: InterruptedException) {}
            synchronized(closeHoldGuard) { if (closeHoldGen == gen) closeHold.release() }
        }, "portal-close-hold").apply { isDaemon = true; start() }
    }

    override fun guestAction(which: String?) {
        when (which) {
            // The panel stays over a live guest; the sheet then offers Resume.
            "panel" -> {
                val g = guest ?: return
                markOnTop(g.task, false)
                chromeHide()
                syncSheetGuest()
            }
            // RearActivity has gone behind (moveTaskToBack); the guest is on top again. One
            // the shell sheet hid on the front has to be brought back for that to be true.
            "resume" -> {
                val g = guest ?: return
                if (g.hiddenOnFront) { synchronized(placing) { unhide("the panel's Resume") }; return }
                markOnTop(g.task, true)
                chromeShow()
                syncSheetGuest()
                wake(if (placedDisplayId >= 0) placedDisplayId else Panel.DISPLAY_ID)
            }
            // Read under the lock: a launch may have replaced the guest since the panel asked.
            "front" -> synchronized(placing) {
                val g = guest ?: return
                moveToDisplay(g.task, 0)
                shapeForFront(g.task)
                endGuest("sent to the front")
            }
            // Out of Recents (its task removed) and ended, services and all ([endProcess]). Not
            // force-stop: that killed it
            // but left it in Recents, where it looked still open on the front (the owner,
            // 2026-11-08), and a force-stopped app gets no notifications or alarms until it is
            // opened again.
            "close" -> synchronized(placing) {
                val g = guest ?: return
                startedPids.remove(g.pkg)
                if (g.onPrivate) {
                    // Private display tears down immediately; remove task + stop process off-path on modeWorker.
                    endGuest("closed")
                    stopAfterClose(g.pkg, removeTask = g.task)
                } else {
                    exec("am stack remove ${g.task}")
                    endGuest("closed")
                    stopAfterClose(g.pkg)
                }
            }
            else -> Log.w(TAG, "portal: unknown guest action '$which'")
        }
    }

    // -- the portal sheet, in the shell ---------------------------------------------------
    //
    // See specs/2026-10-28-app-portal-shell-sheet-design.md. The sheet is a layer of ours
    // (ShellSheet) and its input is the raw rear touchscreen (getevent → RearTouches →
    // EdgeGestures), so the first swipe counts over the panel and over a guest, locked or
    // not, and nothing is ever started to show it.
    //
    // THE TOUCH WATCH runs while the rear is lit and ours: the panel placed and not asleep
    // on purpose, or a guest on top (the panel's own sleep timer runs out behind a guest;
    // the guest is still lit). One getevent at a time, started and stopped by
    // [syncTouchWatch] — from show/wake/setDozing/hide, guest changes, and every keep-alive
    // tick as the safety net for a getevent that died.
    //
    // THE SHEET: [sheetLock] guards the gestures, [motion] and the flags below. The reader
    // thread feeds touches; [sheetClock], one thread, runs begin()/end() (end() may block
    // for its join, never on the reader), the settle's frames and the pages' — so
    // begin and end are applied in the order they were asked for.

    private val touchWatch = AtomicReference<Process?>(null)
    private val touchLock = Any()
    @Volatile private var rearTouch: Triple<String, Int, Int>? = null
    /** No rear touchscreen found: not asked again before this uptime. */
    @Volatile private var rearTouchRetryAt = 0L
    private var warnedNoRearTouch = false

    private fun touchWanted() = placedDisplayId >= 0 && PortalAction.rearTouchEnabled(
        panelAod = panelAod,
        dozing = dozing,
        guestOnTop = guest?.onTop == true,
        cameraUp = cameraUp(),
    )

    /** The watch running if and only if [touchWanted]. Any thread. */
    private fun syncTouchWatch() = synchronized(touchLock) {
        val running = touchWatch.get()?.isAlive == true
        when {
            touchWanted() && !running -> startTouchWatch()
            !touchWanted() && running -> stopTouchWatch()
        }
        syncVolumeKeyWatch()
    }

    private val volKeyProcs = java.util.Collections.synchronizedList(ArrayList<Process>())
    @Volatile private var volKeyDevices: List<String>? = null
    @Volatile private var volKeyRetryAt = 0L

    private fun syncVolumeKeyWatch() {
        val alive = synchronized(volKeyProcs) { volKeyProcs.any { it.isAlive } }
        when {
            touchWanted() && !alive -> startVolumeKeyWatch()
            !touchWanted() && alive -> stopVolumeKeyWatch()
        }
    }

    private fun startVolumeKeyWatch() {
        stopVolumeKeyWatch()
        val devs = volKeyDevices ?: run {
            if (android.os.SystemClock.uptimeMillis() < volKeyRetryAt) return
            VolumeKeyParser.devices(exec("getevent -pl")).also { found ->
                if (found.isNotEmpty()) volKeyDevices = found
                else volKeyRetryAt = android.os.SystemClock.uptimeMillis() + TOUCH_RETRY_MS
            }
        }
        if (devs.isEmpty()) return
        for (dev in devs) {
            val proc = try {
                ProcessBuilder("sh", "-c", "exec getevent ${shellQuote(dev)}").redirectErrorStream(true).start()
            } catch (e: Exception) {
                Log.w(TAG, "volume watch ($dev): getevent failed: ${e.message}")
                continue
            }
            volKeyProcs.add(proc)
            guarded {
                val startedAt = android.os.SystemClock.uptimeMillis()
                var events = 0
                try {
                    proc.inputStream.bufferedReader().useLines { lines ->
                        for (line in lines) {
                            val dir = VolumeKeyParser.parseDirection(line)
                            if (dir == 0) continue
                            events++
                            if (panelAod || dozing || pocketed || placedDisplayId < 0) continue
                            val before = readMediaVolumeState()
                            strip.pokeVolume()
                            volumeWorker.schedule({
                                runCatching {
                                    if (!proc.isAlive || panelAod || dozing || pocketed || placedDisplayId < 0) return@runCatching
                                    val after = readMediaVolumeState() ?: return@runCatching
                                    val frontLockedOrOff = phoneLocked() || context?.getSystemService(android.hardware.display.DisplayManager::class.java)
                                        ?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.state != android.view.Display.STATE_ON
                                    if (before != null && after.first == before.first && frontLockedOrOff) {
                                        val notch = (after.second / 15).coerceAtLeast(1)
                                        val nextStep = (after.first + dir * notch).coerceIn(0, after.second)
                                        if (nextStep != after.first) writeMediaVolumeStep(nextStep)
                                        strip.setVolume(nextStep.toFloat() / after.second.toFloat(), reveal = true)
                                    } else {
                                        strip.setVolume(after.first.toFloat() / after.second.toFloat(), reveal = true)
                                    }
                                }
                            }, 35L, java.util.concurrent.TimeUnit.MILLISECONDS)
                        }
                    }
                } catch (_: java.io.IOException) {
                } catch (e: Throwable) {
                    Log.w(TAG, "volume watch ($dev) stopped: ${e.message}")
                } finally {
                    runCatching { proc.destroy() }
                    volKeyProcs.remove(proc)
                    val lived = android.os.SystemClock.uptimeMillis() - startedAt
                    if (lived < TOUCH_SHORT_LIFE_MS) volKeyDevices = null
                }
            }.apply { isDaemon = true; name = "portal-vol-$dev"; start() }
        }
    }

    private fun stopVolumeKeyWatch() {
        val copy = synchronized(volKeyProcs) {
            volKeyProcs.toList().also { volKeyProcs.clear() }
        }
        for (proc in copy) runCatching { proc.destroy() }
    }

    /** Under [touchLock]. */
    private fun startTouchWatch() {
        stopTouchWatch()
        val device = rearTouch ?: run {
            if (android.os.SystemClock.uptimeMillis() < rearTouchRetryAt) return
            BandTap.rearDevice(exec("getevent -pl")).also { d ->
                if (d != null) rearTouch = d
                else {
                    rearTouchRetryAt = android.os.SystemClock.uptimeMillis() + TOUCH_RETRY_MS
                    if (!warnedNoRearTouch) {
                        warnedNoRearTouch = true
                        Log.w(TAG, "portal: no rear touchscreen in getevent — no sheet, no Back")
                    }
                }
            }
        } ?: return
        val (path, maxX, maxY) = device
        val proc = try {
            ProcessBuilder("sh", "-c", "exec getevent $path").redirectErrorStream(true).start()
        } catch (e: Exception) { Log.w(TAG, "portal: getevent failed: ${e.message}"); return }
        touchWatch.set(proc)
        // Its pull bands start where this rear's lenses end, in panel units.
        val gestures = EdgeGestures(geometry.cutoutUnits)
        // On the dome a finger goes any way; on the strips over and under it, it moves the sheet.
        // Only on the open sheet at rest with its apps whole — not scrolled up to the sliders,
        // whose drags are theirs and the sheet's: with the dome's part taken from where it
        // stands unscrolled, a finger on the sliders was the dome's, and neither moved them nor
        // brought the sheet back down (the owner, 2026-11-10). Asked as a finger's drag starts,
        // on the reader's thread under the sheet's lock, as every action is.
        gestures.roams = { x, y ->
            portalDome && !sheetLocked && runCatching {
                val at = motion.settled(android.os.SystemClock.uptimeMillis())
                at != null && motion.heading && PortalSheet.scroll(at) < 0.5f && PortalDome.turns(sheetLayout()).contains(x, y)
            }.getOrDefault(false)
        }
        synchronized(sheetLock) {
            gestures.sheet = sheetUp
            gestures.swapTopPulls = swapTopPulls
            this.gestures = gestures
        }
        guarded {
            // Ensure control centre and notifications have their typeface/overlays even if the sheet waits.
            ensureShellFaces()
            // The font and the layer stack, off every binder thread and before the first pull.
            sheetOrNull()
            // And the capture, once, so the first cover is taken in this process, not by screencap.
            RearCapture.warm(rearDisplay())
            val touches = RearTouches(maxX, maxY)
            val multiTaps = MultiTapTracker(maxX, maxY)
            // The same lines, every finger, for a guest on a private display. After the first
            // finger's gestures, so that a pull claimed on this very frame is not forwarded.
            val rear = geometry
            val curGuest = guest
            val area = privateDisplay?.takeIf { it.displayId == curGuest?.privateDisplay }?.area
            val forward = TouchForward(
                maxX, maxY, rear.widthPx, rear.heightPx,
                area?.left ?: if (curGuest?.wide == true) 0 else rear.cutoutPx,
                backLeft = EdgeGestures.BACK_LEFT * rear.fitX, slop = EdgeGestures.SLOP * rear.fitX,
            ).apply { appW = area?.width ?: 0 }
            touchForward = forward
            val startedAt = android.os.SystemClock.uptimeMillis()
            var events = 0
            // One line at a time from either source: the touchscreen, or in a debug build the
            // demo's made-up finger (DemoTouchFeed), which shares this watch's state.
            val feedLock = Any()
            fun take(line: String) = synchronized(feedLock) {
                val now = android.os.SystemClock.uptimeMillis()
                for (e in touches.feed(line, now)) {
                    events++
                    onRearTouch(e, gestures)
                }
                for (mt in multiTaps.feed(line, now)) {
                    onRearMultiTap(mt.x, mt.y, mt.atMs, gestures)
                }
                forwardOut(forward.feed(line, now, ::forwardOpen))
            }
            if (BuildConfig.DEBUG) DemoTouchFeed.attach(proc) { take(it) }
            try {
                proc.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) take(line)
                }
                forwardOut(forward.cancel(android.os.SystemClock.uptimeMillis()))
            } catch (_: java.io.IOException) {
                // A finger down as the reader goes is left open on the app otherwise.
                forwardOut(forward.cancel(android.os.SystemClock.uptimeMillis()))
                // The stream closing under us is how stopTouchWatch() ends this.
            } catch (e: Throwable) {
                Log.w(TAG, "portal: touch watch stopped", e)
            } finally {
                runCatching { proc.destroy() }
                val lived = android.os.SystemClock.uptimeMillis() - startedAt
                // A watch that ended at once, or read nothing, may have had a stale device
                // path (input devices renumber): the next start asks getevent again.
                if (lived < TOUCH_SHORT_LIFE_MS || events == 0) rearTouch = null
                // Died on its own (stopTouchWatch had not taken it): a sheet up has no reader
                // left to close it — its blocker would hold every touch — so it goes now,
                // and the watch comes back. Not at once after a quick death, so a getevent
                // that cannot run is not respawned in a loop: the keep-alive tick does it.
                if (touchWatch.compareAndSet(proc, null)) {
                    Log.w(TAG, "portal: the touch watch died after ${lived} ms, $events events")
                    closeSheetNow("the touch watch died", bannerLeaves = true)
                    if (lived >= TOUCH_SHORT_LIFE_MS) syncTouchWatch()
                }
            }
        }.apply { isDaemon = true; name = "portal-touches"; start() }
    }

    /** No touches read; a sheet up goes with it, since nothing could close it any more. */
    private fun stopTouchWatch() {
        cameraDrag?.cancel()
        cameraDrag = null
        stopVolumeKeyWatch()
        val proc = touchWatch.getAndSet(null) ?: return
        runCatching { proc.destroy() }
        // The watch stops as the panel lets go of a rear that is lit yet: the banner needs no finger,
        // and goes as it goes by itself (cut here, it vanished at a double tap; the owner, 2026-11-23).
        closeSheetNow("the touch watch stopped", bannerLeaves = true)
    }

    private val sheetLock = Any()
    /** The watch's classifier; one per getevent, none before the first. Under [sheetLock]. */
    private var gestures: EdgeGestures? = null
    private val motion = SheetMotion()
    /** From an opening's begin until its end is asked for. Written under [sheetLock]; [forwardOpen] reads it off it. */
    @Volatile private var sheetUp = false
    /** begin() asked for and not yet run on [sheetClock]. Under [sheetLock]. */
    private var beginPending = false
    /** This finger is moving the sheet (a pull or a drag on it). Under [sheetLock]. */
    private var driving = false
    /** Where the current finger landed: a drag is measured from there. Under [sheetLock]. */
    private var touchDownY = 0f
    /** And across: a sideways drag is measured from there. Under [sheetLock]. */
    private var touchDownX = 0f
    /** The grid's pages: which shows, and their slide. Under [sheetLock]. */
    private val pager by lazy { SheetPager(sheetLayout().pageStride) }
    /** True when the current finger landed on a gliding grid/dome and stopped its momentum. Under [sheetLock]. */
    private var stoppedGlideOnDown = false
    /** What this finger's sideways drag moves (PortalSheet.swipe), decided as it starts. Under [sheetLock]. */
    private var slide = PortalSheet.Swipe.NONE
    /** A slider drag's app, the DPI its thumb started at, and where it is now. Under [sheetLock]. */
    private var sliderPkg: String? = null
    private var sliderFrom = 0
    private var sliderAt = 0
    /** The width slider's drag, as the DPI's: whose, from where, and to where (null: the whole). Under [sheetLock]. */
    private var widthPkg: String? = null
    private var widthFrom: Int? = null
    private var widthAt: Int? = null
    /**
     * And when: a drag is timed from there too. Grabbed at the pull's own time, its first step
     * took "1 ms" and every pull read as a flick. Under [sheetLock].
     */
    private var touchDownAt = 0L
    /** Run once the sheet is down: the tapped app's launch, a button's choice. Under [sheetLock]. */
    private var afterShut: (() -> Unit)? = null
    /**
     * [afterShut] is a button's choice that holds the frame's veil (PortalFrame.holdVeil):
     * the choice lets it go when it has run, and a choice dropped unrun lets it go here
     * ([dropChoice], [sheetDown]) — never left holding. Under [sheetLock].
     */
    /** No choice to run after all. Under [sheetLock]. */
    private fun dropChoice() {
        afterShut = null
        releaseCurtain()
    }

    /** The curtain was raised for a launch chosen on the sheet, and is not yet let fall. */
    @Volatile private var curtainHeld = false

    /** That curtain let fall, once: the launch done, or never to come. Any thread. */
    private fun releaseCurtain() {
        val held = synchronized(curtainLock) { curtainHeld.also { curtainHeld = false } }
        if (held) runCatching { curtain.fall() }
    }
    private val curtainLock = Any()
    private var anim: java.util.concurrent.ScheduledFuture<*>? = null
    /** The button (or the slider's part, PortalSheetPainter.PRESS_*) shown pressed, or -1. Under [sheetLock]. */
    private var pressed = -1
    /** The guest as the sheet shows it: null none (no buttons), true on top (Panel), false behind (Resume); with either, the DPI slider. */
    @Volatile private var sheetGuestOnTop: Boolean? = null
    /** The drawer is rising to close the guest on top: no toolbar, no sliders, only the apps. */
    @Volatile private var sheetCleanDrawer = false
    /** The drawer is rendered static in the back while closing an app (no bottom-up arrival animation). */
    @Volatile private var sheetStaticDrawer = false
    /** Active token for the unified HyperOS close morph overlay, or -1 when inactive. */
    @Volatile private var closeMorphToken = -1
    /** Active token for an in-flight app open morph (interruptible mid-open via swipe-up!). */
    @Volatile private var openMorphToken = -1
    /** Active token for an interrupted-open close glide still finishing back into its drawer icon. */
    @Volatile private var finishingMorphToken = -1
    @Volatile private var openMorphSession = -1L
    @Volatile private var openMorphResumeTask = -1
    @Volatile private var openInterruptActive = false
    /** Monotonic launch generation so rapid open/close interrupts immediately supersede stale launches. */
    @Volatile private var launchSeq = 0L
    @Volatile private var interruptCommitSeq = 0L
    /** Live 2D touch coordinates & velocity (panel units / px per sec) for dynamic 2D fling-to-close. */
    private var touchLastX = 0f
    private var touchLastY = 0f
    private var touchLastAt = 0L
    private var touchVelXPx = 0f
    private var touchVelYPx = 0f
    /** An app tapped in the drawer is starting/expanding out of its icon: freeze drawer layout and block double-taps. */
    @Volatile private var sheetLaunching = false
    /** The package whose icon the clean drawer is closing into, while [sheetCleanDrawer] is set. */
    @Volatile private var cleanDrawerPkg: String? = null
    /** The task of the guest the clean drawer is closing. */
    @Volatile private var cleanDrawerTask = -1
    /** The sheet's settle to open has ended; close the guest once the drawn drawer reaches rest. */
    @Volatile private var cleanCloseAtRest = false
    /** The guest on top is to close once the sheet opens (or as it starts to, when it can shrink). */
    @Volatile private var sheetClosePending = false
    @Volatile private var sheetLook: Triple<com.newrearui.launcher.data.PanelTheme, com.newrearui.launcher.data.GlassStyle?, com.newrearui.launcher.data.MaterialYouPalette>? = null
    @Volatile private var sheetSeeThrough = false
    @Volatile private var sheetGlassEnabled = true
    @Volatile private var sheetGlassElements: Map<String, com.newrearui.launcher.data.GlassElementOverride> = emptyMap()
    @Volatile private var sheetTextColor: Int = 0xFFFFFFFF.toInt()
    @Volatile private var sheetAppNameColor: Int = 0xFFFFFFFF.toInt()

    private val sheetClock: java.util.concurrent.ScheduledExecutorService by lazy {
        java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "portal-sheet-clock").apply { isDaemon = true }
        }
    }

    @Volatile private var shellSheet: ShellSheet? = null
    /** The panel's theme and chosen font as the sheet's face was last built for (under [sheetMaking]). */
    @Volatile private var sheetType: Pair<com.newrearui.launcher.data.PanelTheme, com.newrearui.launcher.data.PanelFont?> =
        com.newrearui.launcher.data.PanelTheme.GLASS to null
    /** The font did not load: no new try before this uptime. */
    @Volatile private var sheetFontRetryAt = 0L
    private val sheetMaking = Any()

    /** The sheet, made once the panel's font is in hand; null if it cannot be (tried again after a minute). */
    private fun sheetOrNull(): ShellSheet? {
        shellSheet?.let { return it }
        if (android.os.SystemClock.uptimeMillis() < sheetFontRetryAt) return null
        synchronized(sheetMaking) {
            shellSheet?.let { return it }
            if (android.os.SystemClock.uptimeMillis() < sheetFontRetryAt) return null
            val face = sheetFace(sheetType)
            if (face == null) { sheetFontRetryAt = android.os.SystemClock.uptimeMillis() + SHEET_FONT_RETRY_MS; return null }
            val s = ShellSheet(rearLayerStack(), geometry, face)
            controlCenter.face(face)
            notices.face(face)
            strip.face(face)
            s.onProgress = {
                strip.sheetOpen(it)
                val pd = privateDisplay
                if (pd != null) {
                    // A previous run's end() can land after a new clean pull has begun: keep that gesture.
                    if (!(it <= 0.001f && sheetUp && sheetCleanDrawer)) {
                        if (sheetUp && sheetCleanDrawer) {
                            val closeToken = closeMorphToken
                            if (closeToken >= 0) {
                                // Unified 2D HyperOS close morph is driven directly by raw 2D finger tracking in PullMove/PullEnd.
                            } else {
                                cleanDrawerPkg?.let { pkg ->
                                    if (!sheetStaticDrawer) drawerIconRect(pkg, it)?.let(pd::updateCloseTarget)
                                    pd.onSheetProgress(it)
                                    if (it >= 0.999f && cleanCloseAtRest && sheetClosePending) {
                                        sheetClosePending = false
                                        val task = cleanDrawerTask
                                        val session = sheetSession
                                        if (task >= 0) {
                                            Thread({ closeGuestIf(task, pkg, session) }, "portal-close-done").apply { isDaemon = true; start() }
                                        }
                                    }
                                } ?: pd.onSheetProgress(it)
                            }
                        } else pd.onSheetProgress(it)
                    }
                }
            }
            s.onTick = { now -> tickSheetAnim(now) }
            sheetLook?.let { (theme, style, palette) -> s.theme(theme, style, palette, seeThrough = sheetSeeThrough, glassEnabled = sheetGlassEnabled, elements = sheetGlassElements) }
            s.textColor(sheetTextColor)
            s.appNameColor(sheetAppNameColor)
            s.apps(portalApps)
            s.dpiValues(RearDensity.withDefaults(portalDpi))
            s.widthValues(portalWidth)
            s.rotationValues(portalRotation)
            s.frameColor(portalFrameColor)
            s.dpiDefault(sliderDefault())
            s.keepRight(guest?.let { keepsRight(it) } == true)
            s.grid(portalGrid)
            s.names(portalNames)
            s.dome(portalDome)
            s.domeScale(portalDomeScale)
            shellSheet = s
            s.appNameColor(sheetAppNameColor)
            // Again, now that it is published: a setPortalDpi between the first and here told
            // no sheet. The lock makes this one see that write.
            synchronized(dpiLock) {
                s.dpiValues(RearDensity.withDefaults(portalDpi))
                s.widthValues(portalWidth)
                s.rotationValues(portalRotation)
            }
            // And the grid and the names: a payload between the first and here told no sheet.
            s.grid(portalGrid)
            s.names(portalNames)
            s.dome(portalDome)
            s.domeScale(portalDomeScale)
            s.domeAt(dome.pose(android.os.SystemClock.uptimeMillis()))
            s.dpiDefault(sliderDefault())
            syncSheetGuest()
            return s
        }
    }

    /** The panel's face for [type] (theme, chosen font) — see ShellFont.face. */
    private fun sheetFace(type: Pair<com.newrearui.launcher.data.PanelTheme, com.newrearui.launcher.data.PanelFont?>) =
        ShellFont.face(context, type.first, type.second) { exec("pm path $PKG") }

    /**
     * The panel's theme or font changed: the sheet's face follows. A sheet not made yet
     * takes it when it is; one whose new face does not build keeps its old one, and the
     * next payload tries again.
     */
    private fun ensureShellFaces(): PanelType.Face? {
        val face = sheetFace(sheetType) ?: return null
        controlCenter.face(face)
        notices.face(face)
        strip.face(face)
        return face
    }

    private fun restyleSheetFace(type: Pair<com.newrearui.launcher.data.PanelTheme, com.newrearui.launcher.data.PanelFont?>) {
        if (type == sheetType) return
        synchronized(sheetMaking) {
            if (type == sheetType) return
            val face = sheetFace(type) ?: run {
                if (shellSheet == null) sheetType = type
                return
            }
            sheetType = type
            shellSheet?.face(face)
            controlCenter.face(face)
            notices.face(face)
            strip.face(face)
        }
    }

    private fun syncSheetGuest() {
        // There is no in-app app drawer anymore: always keep the clean full app grid with
        // no top Panel/Front/Close pills and no DPI/width/rotation scroll detent.
        val was = sheetGuestOnTop
        sheetGuestOnTop = null
        shellSheet?.guest(null, null)
        shellSheet?.guestIcon(null)
        shellSheet?.dpiDefault(sliderDefault())
        syncSheetKeepRight()
        if (was != null) runCatching { sheetClock.execute { restop() } }
    }

    /** The sheet's "Keep right of the cameras" as the guest's now is. */
    private fun syncSheetKeepRight() {
        // Not offered for one here only for this open: with the front locked it runs nowhere
        // else, and the switch could only make it fail (the owner, 2026-10-30).
        shellSheet?.keepRight(guest?.let { keepsRight(it) } == true)
    }

    /** What the DPI slider stands at for a guest with none of its own: its private display's, or the rear's as read. */
    private fun sliderDefault(): Int? =
        if (guest?.onPrivate == true) RearDensity.privateDefault(geometry) else densityDefault

    /** An open sheet's stops, its pages and its buttons as the guest now has them. On [sheetClock]. */
    private fun restop() = runCatching {
        synchronized(sheetLock) {
            if (!sheetUp) return@synchronized
            val now = android.os.SystemClock.uptimeMillis()
            motion.setDetents(PortalSheet.detents(sheetGuestOnTop), now)
            sheetLayout().let { pager.stride = it.pageStride; pager.pages = it.pages }
            afterMotion(now)
        }
    }.onFailure { Log.w(TAG, "portal sheet: restop failed: ${it.message}") }

    /** The last guest whose icon was looked up off the pinned apps, and what came of it (null while loading or none). */
    @Volatile private var guestIconCache: Pair<String, android.graphics.Bitmap?>? = null

    /**
     * [pkg]'s icon for the sheet's Resume: a pinned app's as the main app sent it; else
     * PackageManager's (it answers uid 2000 through our package's Context), loaded once
     * per guest on a thread of its own — null until it lands, then handed to the sheet.
     */
    private fun guestIconOf(pkg: String): android.graphics.Bitmap? {
        val apps = portalApps
        apps.packages.indexOf(pkg).takeIf { it >= 0 }?.let { i -> apps.icon(i)?.let { return it } }
        guestIconCache?.let { (p, icon) -> if (p == pkg) return icon }
        guestIconCache = pkg to null
        guarded {
            val icon = runCatching { context?.packageManager?.getApplicationIcon(pkg)?.toBitmap(GUEST_ICON_PX, GUEST_ICON_PX) }
                .onFailure { Log.w(TAG, "portal sheet: no icon for $pkg: ${it.message}") }
                .getOrNull()
            if (guestIconCache?.first != pkg) return@guarded
            guestIconCache = pkg to icon
            if (icon != null && guest?.takeIf { it.sheetOnTop != null }?.pkg == pkg) shellSheet?.guestIcon(icon)
        }.apply { isDaemon = true; name = "portal-guest-icon"; start() }
        return null
    }

    /** One touch, on the reader thread. */
    /** When the rear touchscreen last reported anything (elapsedRealtime); 0 before the first. */
    @Volatile private var lastRearTouchAt = 0L

    override fun msSinceRearTouch(): Long =
        lastRearTouchAt.let { if (it == 0L) -1L else android.os.SystemClock.elapsedRealtime() - it }

    /** Secondary multitouch finger tap on the open App Drawer (Vivo OriginOS rapid icon switching). */
    private fun onRearMultiTap(x: Float, y: Float, atMs: Long, from: EdgeGestures) {
        if (panelAod && guest?.onTop != true) return
        lastRearTouchAt = android.os.SystemClock.elapsedRealtime()
        synchronized(sheetLock) {
            if (from !== gestures) return
            if (!sheetUp || sheetLocked || !sheetAlive()) return
            if (controlCenter.isUp || notices.isUp || panelControlCenter) return
            if (driving || domeHeld || slide != PortalSheet.Swipe.NONE || binOwns || pillOwns || stripVolDragging || openInterruptActive) return
            // Strictly forbidden while closing an app!
            if (sheetClosePending || closeMorphToken >= 0 || finishingMorphToken >= 0 || iconOpen.isClosingActive()) return
            tap(x, y, atMs, multiTapOnly = true)
        }
    }

    private fun onRearTouch(e: RearTouches.Event, from: EdgeGestures) {
        if (panelAod && guest?.onTop != true) {
            from.feed(e)
            return
        }
        lastRearTouchAt = android.os.SystemClock.elapsedRealtime()
        guestHoldTouch(e)
        // Used over the panel, the list keeps it awake as the sheet does.
        if (e is RearTouches.Down && notices.isUp) runCatching { events?.onPanelPoke() }
        var back = false
        synchronized(sheetLock) {
            if (from !== gestures) return
            if (e is RearTouches.Down) {
                touchDownX = e.x
                touchDownY = e.y
                touchDownAt = e.atMs
                touchLastX = e.x
                touchLastY = e.y
                touchLastAt = e.atMs
                touchVelXPx = 0f
                touchVelYPx = 0f
                if (panelCcDragging && !panelControlCenter) panelCcDragging = false
                strip.poke()
            } else if (e is RearTouches.Move) {
                val dtMs = e.atMs - touchLastAt
                if (dtMs in 1L..120L) {
                    val vx = ((e.x - touchLastX) * geometry.fitX) * (1000f / dtMs.toFloat())
                    val vy = ((e.y - touchLastY) * geometry.fitY) * (1000f / dtMs.toFloat())
                    touchVelXPx = 0.65f * vx + 0.35f * touchVelXPx
                    touchVelYPx = 0.65f * vy + 0.35f * touchVelYPx
                } else if (dtMs > 120L) {
                    touchVelXPx = 0f
                    touchVelYPx = 0f
                }
                touchLastX = e.x
                touchLastY = e.y
                touchLastAt = e.atMs
            } else if (e is RearTouches.Up) {
                if (e.atMs - touchLastAt > 75L) {
                    touchVelXPx = 0f
                    touchVelYPx = 0f
                }
                touchLastX = e.x
                touchLastY = e.y
            }
            if (e is RearTouches.Down && panelCcTopOpening) {
                panelCcTopOpening = false
                runCatching { events?.onPanelControlCenterRelease(0f, 0f, false, true) }
            }
            if (panelCcTopOpening) {
                val gestureActions = from.feed(e)
                var released = false
                for (ga in gestureActions) when (ga) {
                    is EdgeGestures.Action.TopPullMove -> {
                        val ms = maxOf(e.atMs - panelCcLastAt, 4L)
                        panelCcVelocity = 0.6f * ((ga.y - panelCcLastY) / ms) + 0.4f * panelCcVelocity
                        panelCcLastY = ga.y
                        panelCcLastAt = e.atMs
                        runCatching { events?.onPanelControlCenterDrag(ga.y - touchDownY, true) }
                    }
                    is EdgeGestures.Action.TopPullEnd -> {
                        panelCcTopOpening = false
                        released = true
                        val v = if (e.atMs - panelCcLastAt > 80L) 0f else panelCcVelocity
                        runCatching { events?.onPanelControlCenterRelease(ga.y - touchDownY, v, true, true) }
                    }
                    EdgeGestures.Action.Cancel -> {
                        panelCcTopOpening = false
                        released = true
                        runCatching { events?.onPanelControlCenterRelease(0f, 0f, false, true) }
                    }
                    else -> Unit
                }
                if (e is RearTouches.Up && panelCcTopOpening) {
                    panelCcTopOpening = false
                    if (!released) {
                        val v = if (e.atMs - panelCcLastAt > 80L) 0f else panelCcVelocity
                        runCatching { events?.onPanelControlCenterRelease(panelCcLastY - touchDownY, v, true, true) }
                    }
                }
                return
            }
            if (!faceContact && !(sheetUp && sheetLocked) && notices.touchBanner(e)) return
            val gestureActions = from.feed(e)
            if (cameraEdgeTouch(e, from.onBackBand)) return
            if (faceScreenTouch(e)) return
            if (notices.isUp && guest?.sheetOnTop != true) {
                val topStart = gestureActions.filterIsInstance<EdgeGestures.Action.TopPullStart>().firstOrNull()
                if (topStart != null) {
                    notices.closeNow("switched to control centre", bannerLeaves = true)
                    panelCcTopOpening = true
                    panelCcLastY = topStart.y
                    panelCcLastAt = e.atMs
                    panelCcVelocity = 0f
                    runCatching { events?.onPanelControlCenterDrag(topStart.y - touchDownY, true) }
                    return
                }
            }
            // The recent-apps opener's pill: a tap on one of its apps opens it, and the guest
            // under it never sees that finger.
            if (backChevron.touchPill(e)) return
            // The screenshot's bin, and the recording's pill: nothing under them sees their finger.
            if (binTouch(e)) return
            if (pillTouch(e)) return
            // Middle-left circular X closes the lock pad immediately on tap.
            if (lockCloseTouch(e)) return
            // A pattern lock's dots take their finger before anything reads it as a pull.
            if (patternTouch(e)) return
            // PIN taps are handled from raw contacts, without the sheet gesture's short tap timeout.
            if (pinKeyTouch(e)) return
            // Dragging in the camera space adjusts media volume on the curved camera-strip bar.
            if (stripVolumeTouch(e)) return
            // The control centre over a guest takes its own first: its top pull, and every
            // finger while it is down (ShellControlCenter.touch).
            // The keypad up over them: its fingers are its own, not the panes' waiting under it.
            val actions = if (sheetUp && sheetLocked) gestureActions
            else notices.touch(e, controlCenter.touch(e, gestureActions, ::controlCenterOpens), ::noticesOpens)
            // Xiaomi's chevron is under a private guest's picture, so ours (BackChevron).
            backChevron.touch(e) { from.onBackBand && forwardOpen() }
            for (a in actions) if (sheetAction(a, e.atMs)) back = true
            if (e is RearTouches.Up && panelCcDragging) {
                panelCcDragging = false
                val v = if (e.atMs - panelCcLastAt > 80L) 0f else panelCcVelocity
                runCatching { events?.onPanelControlCenterRelease(panelCcLastY - touchDownY, v, true, false) }
            }
        }
        if (back) sendBackOnce()
    }

    // -- the guest hold: the back kept lit over a guest ----------------------------------
    //
    // See GuestHold for why and when, DisplayWakeLock for what is held, and the reading of
    // what it can and cannot do against a sleep. Here only the plumbing:
    //
    // ONE THREAD, ONE TIMER. [holdHandler] does the looking, its one delayed [holdCheck] is
    // the only timer there is, and it is replaced at every look; GuestHold asks for none when
    // there is nothing to hold, so a back nobody touches has nothing running for it.
    //
    // THE TOUCH PATH TAKES NO LOCK and is not delayed: [guestHoldTouch] reads volatiles, and
    // while held it has nothing to do at all — the timer, when it comes, reads
    // [lastRearTouchAt] and moves itself out. Otherwise it posts one look ([holdQueued], so a
    // finger's moves are one post), and that is where the display is read (a binder call) and
    // the lock taken. [holdLock] is a leaf: nothing is called under it but the display's
    // state and the power manager, and the anything-may-call [syncGuestHold] only posts, so it
    // is safe from under [placing] and everywhere else.
    //
    // WHAT PUTS THE BACK DOWN GOES FIRST: a sleep on purpose and a pocket let go on their own
    // thread before they go on ([syncGuestHoldNow]); a double tap is caught at its second
    // landing. The back going dark any other way (the power button, HyperOS's own sleep) is
    // seen by a display listener while held; the keep-alive tick is the net under that, for a
    // listener that hears nothing in this process. A display with no Context here reads as
    // dark, so before Shizuku 13 there is no hold, and the rear keeps HyperOS's own timeout.

    private val holdLock = Any()
    private val guestHold = GuestHold()
    @Volatile private var rearTimeoutMs: Long = RearActivity.AWAKE_MS
    private val backLock = DisplayWakeLock("NewRearUi:guest-hold")
    private val handoffLock = DisplayWakeLock("NewRearUi:reveal-hold")
    private val closeHold = DisplayWakeLock("NewRearUi:close-hold")
    private val closeHoldGuard = Any()
    private var closeHoldGen = 0
    private val aodLock = DisplayWakeLock("NewRearUi:aod-hold")
    private var aodLockHeld = false
    private val backGuard = BackGuard()
    /**
     * A private guest's display held awake for as long as the back is, one lock in step with the
     * other. It has a power group of its own and so its own screen timeout (it may be shorter than
     * the hold's thirty seconds), and no input of its own but what we inject. Only for that long:
     * a lit display of any group keeps the phone out of suspend, so never for its whole life.
     */
    private val privateLock = DisplayWakeLock("NewRearUi:private-display")
    private var privateLockDisplayId = -1
    /** The last the hold's look saw of a private guest and the rear's light: chrome goes with an edge of that. Under [holdLock]. */
    private var privateLight: Pair<Int, Boolean>? = null
    private var holdListening = false
    private val doubleTaps = GuestHold.DoubleTaps()
    /** Mirrors [GuestHold.held] for the touch path, which takes no lock. */
    @Volatile private var holdTaken = false
    @Volatile private var lastDoubleTapAt = 0L
    private val holdQueued = java.util.concurrent.atomic.AtomicBoolean(false)
    private val holdHandler by lazy {
        android.os.Handler(android.os.HandlerThread("portal-hold").apply { isDaemon = true; start() }.looper)
    }
    /** The one timer. Its own Runnable, so a look's replacing it never takes a queued look. */
    private val holdCheck = Runnable { syncGuestHoldNow() }
    private val holdLook = Runnable {
        holdQueued.set(false)
        syncGuestHoldNow()
    }
    private val holdDisplays by lazy { context?.getSystemService(android.hardware.display.DisplayManager::class.java) }
    /** While there is something to look after: [syncHoldListening]. Any change posts a look, which reads the state; a refresh rate's costs one read. */
    private val holdDisplayListener = object : android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == rearDisplay()) syncGuestHold()
        }
    }

    /** One touch, on the reader thread: see above. */
    private fun guestHoldTouch(e: RearTouches.Event) {
        when (e) {
            is RearTouches.Down -> if (doubleTaps.down(e.x, e.y, e.atMs)) {
                lastDoubleTapAt = android.os.SystemClock.elapsedRealtime()
                if (holdTaken) { syncGuestHold(); return }
            }
            is RearTouches.Up -> doubleTaps.up(e.x, e.y, e.atMs)
            is RearTouches.Move -> Unit
        }
        if (holdTaken || guest?.onTop != true || dozing || pocketed) return
        syncGuestHold()
    }

    /** A look, soon, on [holdHandler]. Any thread, under any lock. */
    private fun syncGuestHold() {
        if (holdQueued.compareAndSet(false, true)) holdHandler.post(holdLook)
    }

    /**
     * The look: what [GuestHold] says, done here and now. On [holdHandler], or a binder thread
     * that wants the lock gone before it goes on. Nothing it throws gets out: on the handler's
     * thread that would end the process, the sheet and the frame with it.
     */
    private fun syncGuestHoldNow() {
        try {
            synchronized(holdLock) {
                val g = guest
                val onTop = g != null && g.onTop && !g.hiddenOnFront
                val display = rearDisplay()
                val now = android.os.SystemClock.elapsedRealtime()
                // No guest on top: no need to ask the display.
                val lit = if (onTop) rearLit(display) else null
                val onPrivate = onTop && g?.onPrivate == true
                if (onTop) privateLit = lit != false
                val s = guestHold.step(
                    guestOnTop = onTop,
                    rearLit = lit,
                    dozing = dozing,
                    pocketed = pocketed,
                    // Its opening counts as a touch: held from the moment it is up (GuestHold.openedAt).
                    lastTouchAt = maxOf(lastRearTouchAt, guestHold.openedAt(onTop, lit, now)),
                    // With the guard on a double tap is the app's: no sleep to get out of the way of.
                    // On a private display likewise: the panel under it has the focus, and its flag.
                    doubleTapAt = if (backGuard.on || onPrivate) 0L else lastDoubleTapAt,
                    now = now,
                    appHolding = (onPrivate && privateAppHolds) || (!onPrivate && rearGuestHolds),
                    holdMs = rearTimeoutMs,
                )
                when (s.act) {
                    GuestHold.Act.TAKE -> if (backLock.acquire(display)) {
                        guestHold.taken()
                        holdTaken = true
                        val desc = if (rearTimeoutMs <= 0L) "until locked/sleep" else "${rearTimeoutMs / 1000} s past the last touch"
                        Log.i(TAG, "portal: holding the back lit, $desc")
                    }
                    GuestHold.Act.LET_GO -> {
                        // Ran out: HyperOS's own ten seconds from here, bright and then dim, as
                        // the panel's let-go gets by ON_AFTER_RELEASE. Before the release, while
                        // the group is still up: after it the expired timeout cuts it to dark.
                        if (s.tail) backLock.poke(display)
                        letGoLocked(s.why ?: "")
                    }
                    GuestHold.Act.NONE -> Unit
                }
                // A double tap is the app's while it is on top of a lit back. Dark, the guard
                // goes: it takes the rear's touch double tap with it, and that is what wakes it.
                // Never for one on a private display: the panel's focus is its guard (PrivateDisplay).
                backGuard.set(GuestHold.guards(onTop && !onPrivate, lit))
                syncPrivateLock(if (onPrivate) g else null)
                syncAodHoldLocked(display)
                if (onPrivate) privateLightEdge(g!!, lit)
                syncHoldListening()
                holdHandler.removeCallbacks(holdCheck)
                if (s.recheckInMs >= 0L) holdHandler.postDelayed(holdCheck, s.recheckInMs)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "portal: the guest hold's look failed", e)
        }
    }

    /** Under [holdLock]. [g]: the guest on a private display on top, if any. */
    private fun syncPrivateLock(g: Guest?) {
        val targetDisplay = if (holdTaken && g != null) g.privateDisplay else -1
        if (targetDisplay == privateLockDisplayId) return
        if (privateLockDisplayId >= 0) {
            privateLock.release()
            privateLockDisplayId = -1
        }
        if (targetDisplay >= 0 && privateLock.acquire(targetDisplay)) {
            privateLockDisplayId = targetDisplay
        }
    }

    /**
     * The rear going dark under a guest on a private display, or lit again, as the display listener
     * has it (nothing covers it to go by, as for one on the rear): the chrome follows, the layer and
     * the app stay as they are. Woken if its own display slept meanwhile. Under [holdLock], whose
     * calls here take only the chrome's own locks.
     */
    private fun privateLightEdge(g: Guest, lit: Boolean?) {
        if (lit == null) return
        val was = privateLight
        privateLight = g.task to lit
        if (!g.placed || was == null || was.first != g.task || was.second == lit) return
        if (lit) {
            chromeShow()
            privateDisplay?.ensureAwake()
        } else chromeHide()
    }

    /** Under [holdLock]. */
    private fun letGoLocked(why: String) {
        backLock.release()
        guestHold.released()
        holdTaken = false
        syncHoldListening()
        Log.i(TAG, "portal: let go of the back — $why")
    }

    /**
     * Under [holdLock]. The display is watched while a guest is on top, dark too: the guard has
     * to be gone the moment it goes dark, or the rear's touch double tap cannot wake it (seen
     * 2026-10-30), and back the moment it lights, or the first double tap after sleeps it.
     */
    private fun syncHoldListening() {
        val want = holdTaken || backGuard.on || guest?.onTop == true
        if (want == holdListening) return
        holdListening = want
        runCatching {
            if (want) holdDisplays?.registerDisplayListener(holdDisplayListener, holdHandler)
            else holdDisplays?.unregisterDisplayListener(holdDisplayListener)
        }
    }

    /** Unconditionally, for the end of the service. */
    private fun letGoOfBack(why: String) {
        try {
            synchronized(holdLock) {
                backGuard.set(false)
                syncPrivateLock(null)
                syncHoldListening()
                if (!holdTaken) return
                holdHandler.removeCallbacks(holdCheck)
                letGoLocked(why)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "portal: letting go of the back failed", e)
        }
    }

    /**
     * The last task a Back was invoked on since the launch began (PortalAction.vanished): its
     * leaving is the user's doing. Reset as each launch starts.
     */
    @Volatile private var backedTask = -1

    /** Backs, one at a time and in order, off the touch reader and every lock it takes. */
    private val backWorker by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { r -> guardedThread("portal-back", r) }
    }

    /**
     * A right-edge swipe over a guest on top (the sheet down): the guest's Back, ONCE, as a
     * system back navigation (SystemBack) — a BACK key never reaches an app on the rear, and
     * Xiaomi's strip's arrives and does nothing (spec "Back on the rear"). Only the guest's:
     * when the focused window is another task's (the front's app) nothing is invoked. One
     * line logged per Back.
     *
     * ON A PRIVATE DISPLAY a key is the way, first: that skip of MIUI's is for displayId 1, and the
     * display's own focus (OWN_FOCUS) takes it to the app's window where the system navigation asks
     * after the globally focused one, which there is the panel's or the front's. Only if the key
     * cannot be sent, the system navigation, which then most likely says it is not the guest's.
     */
    private fun sendBackOnce() {
        val g = guest ?: return
        runCatching {
            backWorker.execute {
                // Still the guest it was swiped for, on top.
                val now = guest?.takeIf { it.task == g.task && it.onTop } ?: return@execute
                val pd = privateDisplay?.takeIf { now.onPrivate && it.displayId == now.privateDisplay }
                // Before the key: if it closes the app, this is all there will be of it.
                val picture = if (pd != null && !dozing) privatePicture() else null
                if (pd?.back() == true) {
                    Log.i(TAG, "portal: Back for ${now.pkg} (task ${now.task}): a key on display ${now.privateDisplay}")
                    backedTask = now.task
                    afterPrivateBack(now, picture)
                    return@execute
                }
                picture?.recycle()
                val o = SystemBack.invoke(now.task, geometry)
                val what = when {
                    o.error != null -> "failed — ${o.error}"
                    o.step == PortalAction.BackStep.INVOKE -> "the guest's callback invoked"
                    o.step == PortalAction.BackStep.NOT_THE_GUEST -> "focus is on task ${o.focusedTask}, not the guest's (the front?) — skipped"
                    o.step == PortalAction.BackStep.NO_CALLBACK -> "the guest's, with no callback — nothing invoked"
                    else -> "no back navigation given — nothing to do"
                }
                Log.i(TAG, "portal: Back ${o.type} for ${now.pkg} (task ${now.task}): $what, ${o.ms} ms")
                if (o.step == PortalAction.BackStep.INVOKE) {
                    // A Back on it may close it: a launch's survive wait must not relaunch it.
                    backedTask = now.task
                    afterBack(now, o.typeCode)
                }
            }
        }.onFailure { Log.w(TAG, "portal: Back not queued: ${it.message}") }
    }

    /**
     * After a Back invoked on [g]: at its root the app closes its task, and the rear falls
     * back to our panel — the guest is over, its frame and camera strip round nothing. That
     * used to wait for the keep-alive's next tick (two seconds, seen on the phone). Now the
     * task is looked for at PortalAction.BACK_CHECKS_MS (`am stack list`), and once it has
     * left the rear the guest ends at once, as the keep-alive would end it. A Back the
     * navigation says closes the task (PortalAction.backMayClose) fades the chrome out as it
     * is invoked, in step with the system's close. A task that stays is not proof the guest is
     * on top: at its root a launcher activity's Back moves the task behind, alive on the rear
     * under our panel. So what the rear shows on top is read (PortalAction.afterBack): the
     * guest's own window, and the chrome is back in; our panel, and the guest is behind it, as
     * Panel leaves it — no frame or strip over the panel, Resume on the sheet, no control
     * centre of ours over it.
     * On a thread of its own, so the next Back does not wait for the checks.
     */
    private fun afterBack(g: Guest, type: Int) {
        val closing = PortalAction.backMayClose(type)
        if (closing) chromeHide()
        guarded {
            val began = android.os.SystemClock.uptimeMillis()
            for (at in PortalAction.BACK_CHECKS_MS) {
                val wait = began + at - android.os.SystemClock.uptimeMillis()
                if (wait > 0) try { Thread.sleep(wait) } catch (_: InterruptedException) { return@guarded }
                if (guest?.task != g.task) return@guarded // replaced or ended meanwhile
                if (!guestStillOnRear(g)) {
                    synchronized(placing) {
                        // Checked again under the lock: a launch since may have moved things.
                        val cur = guest
                        if (cur?.task == g.task && !guestStillOnRear(cur)) {
                            val ms = android.os.SystemClock.uptimeMillis() - began
                            if (dozing) dropGuest("its task closed on Back, $ms ms after it")
                            else endGuest("its task closed on Back, $ms ms after it")
                        }
                    }
                    return@guarded
                }
            }
            // Still there: a Back within the app, or one that moved its task behind the panel.
            val after = if (g.onPrivate) PortalAction.afterPrivateBack(GuestTask.byId(exec("am stack list"), g.task)?.visible)
                else PortalAction.afterBack(rearTop(g), g.pkg, PKG)
            when (after) {
                PortalAction.AfterBack.ON_TOP -> if (closing && guest?.let { it.task == g.task && it.onTop } == true) chromeShow()
                PortalAction.AfterBack.BEHIND -> synchronized(placing) {
                    // Under the lock: a launch or a button since may have changed the guest.
                    if (guest?.task == g.task && markOnTop(g.task, false)) {
                        Log.i(TAG, "portal: ${g.pkg} went behind the panel on Back — the guest still, behind")
                        guestBehind(g.pkg)
                    }
                }
                // Unread or another app's: the keep-alive's next tick decides; the chrome, if the
                // Back faded it, stays down meanwhile rather than come up over the wrong thing.
                PortalAction.AfterBack.UNKNOWN -> Unit
            }
        }.apply { isDaemon = true; name = "portal-back-check"; start() }
    }

    /**
     * After a Back key on a private guest, with its [picture] from just before it (null: none).
     * Most Backs are the app's own, and nothing happens here. One that closes it or puts its task
     * behind asks for it not to be visible at once, while what it draws goes on for a moment: so
     * that is watched for (TaskRead, a read, for [BACK_WATCH_MS] and no more), and as it is seen the
     * picture goes up over the layer, the guest ends or goes behind under it, and the picture slides
     * off the panel, as the app does on the rear. Without a picture the layer just goes. Where the
     * system cannot be asked, the checks every guest gets ([afterBack]).
     */
    private fun afterPrivateBack(g: Guest, picture: android.graphics.Bitmap?) {
        guarded {
            var used = false
            try {
                val began = android.os.SystemClock.uptimeMillis()
                var read: TaskRead.Read
                while (true) {
                    if (guest?.task != g.task) return@guarded
                    read = TaskRead.of(g.task)
                    if (read == TaskRead.Unread) { afterBack(g, -1); return@guarded }
                    if (read == TaskRead.Gone || (read as? TaskRead.Seen)?.visibleRequested == false) break
                    if (android.os.SystemClock.uptimeMillis() - began >= BACK_WATCH_MS) return@guarded
                    Thread.sleep(BACK_WATCH_POLL_MS)
                }
                val isGone = read == TaskRead.Gone
                if (picture != null && closeByBackToDrawer(g, picture, isGone)) {
                    used = true
                    return@guarded
                }
                used = true
                val cover = picture?.let { GuestCover.ofPicture(coverStack, geometry, it) }
                try {
                    // Going, and not yet gone: a moment to tell closing from moved behind.
                    val until = android.os.SystemClock.uptimeMillis() + BACK_GONE_MS
                    while (read != TaskRead.Gone && android.os.SystemClock.uptimeMillis() < until) {
                        Thread.sleep(BACK_WATCH_POLL_MS)
                        read = TaskRead.of(g.task)
                    }
                    synchronized(placing) {
                        if (guest?.task != g.task) return@guarded
                        if (read == TaskRead.Gone) {
                            val ms = android.os.SystemClock.uptimeMillis() - began
                            if (dozing) dropGuest("its task closed on Back, $ms ms after it")
                            else endGuest("its task closed on Back, $ms ms after it")
                        } else if (markOnTop(g.task, false)) {
                            Log.i(TAG, "portal: ${g.pkg} went behind on Back — the guest still, behind")
                            guestBehind(g.pkg)
                        }
                        if (cover != null) reveal(cover, "the panel", rearDisplay(), { awaitPanelLive(g) }) { panelShown(g) }
                    }
                } finally {
                    cover?.remove()
                }
            } finally {
                if (!used) picture?.recycle()
            }
        }.apply { isDaemon = true; name = "portal-private-back"; start() }
    }

    /**
     * Plays the normal HyperOS shrink-to-icon close animation over the App Drawer when a right-edge
     * Back closes or hides a private guest at its root activity.
     */
    private fun closeByBackToDrawer(g: Guest, picture: android.graphics.Bitmap, isGone: Boolean): Boolean {
        if (dozing) return false
        val tokenRef = java.util.concurrent.atomic.AtomicInteger(-1)
        val sheet: ShellSheet
        val targetPd = privateDisplay?.takeIf { g.onPrivate && it.displayId == g.privateDisplay }
        synchronized(sheetLock) {
            if (sheetUp || beginPending || !pullOpens()) return false
            val target = drawerIconRect(g.pkg, progress = 1f) ?: return false
            val closingLoc = drawerIconLocation(g.pkg)
            val area = targetPd?.fullRear ?: GuestShape.full(geometry)
            val s = sheetOrNull() ?: return false
            s.prepareOpen()
            lockPrompt = false
            sheetLocked = backLockedSaid()
            if (sheetLocked) return false
            s.lock(null)
            val startPage = closingLoc?.first ?: 0
            val closingIdx = portalApps.packages.indexOf(g.pkg)
            val session = sheetSession
            sheetCleanDrawer = false
            sheetStaticDrawer = true
            sheetClosePending = false
            closeMorphToken = -1
            openMorphToken = -1
            finishingMorphToken = -1
            openMorphResumeTask = -1
            openInterruptActive = false
            sheetLaunching = false
            gestures?.launching = false
            cleanDrawerPkg = g.pkg
            cleanDrawerTask = -1
            cleanCloseAtRest = false
            syncSheetGuest()
            s.staticArrival(true)
            s.contentBlur(1f)
            if (closingIdx >= 0) s.hiddenApp(closingIdx)
            pager.reset()
            sheetLayout().let { pager.stride = it.pageStride; pager.pages = it.pages }
            if (startPage > 0) pager.jump(startPage)
            motion.reset()
            motion.setDetents(PortalSheet.detents(null), android.os.SystemClock.uptimeMillis())
            motion.snapOpen(PortalSheet.OPEN)
            slide = PortalSheet.Swipe.NONE
            sheetUp = true
            beginPending = true
            driving = false
            gestures?.sheet = true
            dropChoice()
            pressed = -1
            s.page(startPage.toFloat())
            s.sliderDrag(null)
            s.position(PortalSheet.OPEN)
            pokePanel()
            val token = iconOpen.beginBitmapClose(
                iconRectPx = target,
                targetArea = area,
                withWholeBg = (targetPd?.area?.left ?: geometry.cutoutPx) > 0,
                snapshot = picture,
                icon = guestIconOf(g.pkg),
                onBlur = { b -> shellSheet?.contentBlur(b) },
                onFirstFramePosted = {
                    // Hide underlying layer only after Z_CLOSE latches frame 1 -> zero black flash.
                    targetPd?.show(false)
                },
                drawerReady = { s.firstFrameDrawn },
                onLandedBeforeHide = {
                    val t = tokenRef.get()
                    synchronized(sheetLock) {
                        if (finishingMorphToken == t) {
                            finishingMorphToken = -1
                            cleanDrawerPkg = null
                        }
                        if (session == sheetSession && sheetUp && openMorphToken < 0) {
                            sheetStaticDrawer = false
                            shellSheet?.staticArrival(false)
                            shellSheet?.contentBlur(0f)
                            shellSheet?.hiddenApp(-1)
                        }
                    }
                },
            ) {
                val t = tokenRef.get()
                synchronized(sheetLock) {
                    if (finishingMorphToken == t) {
                        finishingMorphToken = -1
                        cleanDrawerPkg = null
                    }
                }
            }
            tokenRef.set(token)
            finishingMorphToken = token
            sheet = s
            beginOnClock(s)
        }
        // Let ShellSheet post its blurred drawer frame first so RearActivity reveals underneath
        // with zero flash, and give finishing activities a brief moment to become TaskRead.Gone.
        val until = android.os.SystemClock.uptimeMillis() + maxOf(100L, BACK_GONE_MS)
        var goneNow = isGone
        while ((!sheet.firstFrameDrawn || !goneNow) && android.os.SystemClock.uptimeMillis() < until) {
            if (!goneNow) goneNow = TaskRead.of(g.task) == TaskRead.Gone
            if (sheet.firstFrameDrawn && goneNow) break
            try { Thread.sleep(BACK_WATCH_POLL_MS) } catch (_: InterruptedException) { break }
        }
        synchronized(placing) {
            if (guest?.task == g.task) {
                chromeHide()
                if (goneNow) {
                    endGuest("its task closed on Back")
                } else if (markOnTop(g.task, false)) {
                    Log.i(TAG, "portal: ${g.pkg} went behind on Back — the guest still, behind")
                    targetPd?.show(false)
                    targetPd?.resetClose(restore = true)
                    guestBehind(g.pkg)
                }
            }
        }
        return true
    }

    /** [g]'s task still on the rear — or on the front behind the keyguard, as Panel hides it. */
    private fun guestStillOnRear(g: Guest): Boolean {
        val at = GuestTask.byId(exec("am stack list"), g.task)?.display
        if (g.onPrivate) return at == g.privateDisplay
        return at == rearDisplay() || (at == 0 && g.hiddenOnFront)
    }

    private fun rearDisplay() = placedDisplayId.takeIf { it >= 0 } ?: Panel.DISPLAY_ID

    /** Under [sheetLock]. True: send Back to the guest. */
    private fun sheetAction(a: EdgeGestures.Action, atMs: Long): Boolean {
        when (a) {
            // Nothing to fetch as the finger lands: the sheet blurs the live rear under it.
            is EdgeGestures.Action.SheetDown -> {
                if (!sheetAlive()) return false
                // While an app is opening from its icon, don't press icons underneath — wait for swipe-up grab!
                if (sheetLaunching && openMorphToken >= 0) {
                    pokePanel()
                    return false
                }
                // Not the end of a pending launch or button: a touch that lifts again lets the
                // shut carry on (tap → resume) and the choice runs. Only a drag drops it.
                pokePanel()
                stopAnim()
                motion.hold(atMs)
                pushPosition(atMs)
                stoppedGlideOnDown = false
                if (pager.settling) { shellSheet?.page(pager.stop(atMs)); stoppedGlideOnDown = true }
                if (dome.settling) { shellSheet?.domeAt(dome.stop(atMs)); stoppedGlideOnDown = true }
                setPressed(motion.settled(atMs)?.let { at -> pressOf(sheetLayout(), a.x, a.y, at) } ?: -1)
            }
            is EdgeGestures.Action.PullStart -> if (sheetUp) {
                if (!sheetAlive()) return false
                // HyperOS-style interruptible open: swiping UP while an app is opening grabs the
                // in-flight card seamlessly at its exact position & scale to close it back into its icon!
                val openToken = openMorphToken
                if (sheetLaunching && openToken >= 0 && a.y < touchDownY && iconOpen.grabOpenToClose(openToken, atMs)) {
                    openInterruptActive = true
                    driving = true
                    val dxPx = (touchLastX - touchDownX) * geometry.fitX
                    val dyUpPx = (touchDownY - a.y) * geometry.fitY
                    iconOpen.updateInterruptFinger(openToken, dxPx, dyUpPx, atMs)
                    return false
                }
                if (sheetLaunching) return false
                // Caught and dragged: a pending launch or button waits for no shut that is coming.
                dropChoice()
                setPressed(-1)
                motion.grab(touchDownY, touchDownAt)
                driving = true
                shellSheet?.position(motion.drag(a.y, atMs))
            // Only a pull from the bottom band opens the sheet — UNLESS the drawer just hid for a
            // newly opened app while the finger was already landing to swipe up and close it!
            } else if (!a.onSheet || (guest?.onTop == true && a.y < touchDownY)) openSheet(a.y, atMs, closeGuest = guest?.onTop == true)
            is EdgeGestures.Action.PullMove -> when {
                openInterruptActive && openMorphToken >= 0 -> {
                    val dxPx = (touchLastX - touchDownX) * geometry.fitX
                    val dyUpPx = (touchDownY - a.y) * geometry.fitY
                    iconOpen.updateInterruptFinger(openMorphToken, dxPx, dyUpPx, atMs)
                }
                panelCcDragging -> {
                    val ms = maxOf(atMs - panelCcLastAt, 4L)
                    panelCcVelocity = 0.6f * ((a.y - panelCcLastY) / ms) + 0.4f * panelCcVelocity
                    panelCcLastY = a.y
                    panelCcLastAt = atMs
                    runCatching { events?.onPanelControlCenterDrag(a.y - touchDownY, false) }
                }
                driving && sheetAlive() -> {
                    shellSheet?.position(motion.drag(a.y, atMs))
                    val closeToken = closeMorphToken
                    if (sheetCleanDrawer && closeToken >= 0) {
                        val dxPx = (touchLastX - touchDownX) * geometry.fitX
                        val dyUpPx = (touchDownY - a.y) * geometry.fitY
                        iconOpen.updateCloseFinger(closeToken, dxPx, dyUpPx, atMs)
                    }
                }
            }
            is EdgeGestures.Action.PullEnd -> {
                if (openInterruptActive) {
                    driving = false
                    openInterruptActive = false
                    finishOpenInterrupt(a.y)
                    return false
                }
                if (panelCcDragging) {
                    panelCcDragging = false
                    val v = if (atMs - panelCcLastAt > 80L) 0f else panelCcVelocity
                    runCatching { events?.onPanelControlCenterRelease(a.y - touchDownY, v, true, false) }
                }
                if (driving) {
                    driving = false
                    if (sheetAlive()) {
                        val releaseVel = motion.currentVelocity(atMs)
                        val target = motion.release(a.y, atMs)
                        val closeToken = closeMorphToken
                        if (sheetCleanDrawer && closeToken >= 0) {
                            val velF = (releaseVel / PortalSheet.OPEN) * 1000f
                            val vxPx = touchVelXPx
                            val vyPx = touchVelYPx
                            val dyUpPx = (touchDownY - a.y) * geometry.fitY
                            val flingSpeed = kotlin.math.hypot(vxPx.toDouble(), vyPx.toDouble()).toFloat()
                            val committedByFling = target >= PortalSheet.OPEN - 1f ||
                                (dyUpPx >= 48f && flingSpeed >= 1150f && vyPx <= 260f)
                            val task = cleanDrawerTask
                            val pkg = cleanDrawerPkg
                            val session = sheetSession
                            val pd = privateDisplay
                            if (committedByFling && pkg != null && task >= 0) {
                                // Snap motion cleanly to OPEN (drawer is already static) so taps work immediately after any diagonal fling!
                                sheetClosePending = false
                                motion.snapOpen(PortalSheet.OPEN)
                                shellSheet?.position(PortalSheet.OPEN)
                                val started = iconOpen.finishClose(
                                    closeToken,
                                    vxPx,
                                    vyPx,
                                    velF,
                                    onLandedBeforeHide = {
                                        // Reveal the resting icon underneath BEFORE Z_CLOSE_ICON hides -> zero flicker!
                                        synchronized(sheetLock) {
                                            if (finishingMorphToken == closeToken) finishingMorphToken = -1
                                            if (session == sheetSession && sheetUp && openMorphToken < 0) {
                                                sheetStaticDrawer = false
                                                shellSheet?.staticArrival(false)
                                                shellSheet?.contentBlur(0f)
                                                shellSheet?.hiddenApp(-1)
                                            }
                                        }
                                    },
                                ) {
                                    synchronized(sheetLock) { if (finishingMorphToken == closeToken) finishingMorphToken = -1 }
                                    closeGuestIf(task, pkg, session)
                                }
                                if (started) {
                                    if (closeMorphToken == closeToken) closeMorphToken = -1
                                    finishingMorphToken = closeToken
                                } else {
                                    if (closeMorphToken == closeToken) closeMorphToken = -1
                                    shellSheet?.contentBlur(0f)
                                    shellSheet?.hiddenApp(-1)
                                    Thread({ closeGuestIf(task, pkg, session) }, "portal-close-done").apply { isDaemon = true; start() }
                                }
                            } else {
                                // Cancelled close: spring buoyantly back to full screen and restore CameraStrip.
                                val started = iconOpen.cancelClose(closeToken, vxPx, vyPx, velF) {
                                    synchronized(sheetLock) {
                                        if (finishingMorphToken == closeToken) finishingMorphToken = -1
                                        if (sheetSession == session) {
                                            pd?.resetClose(restore = true)
                                            syncStrip()
                                            if (sheetUp) sheetDown()
                                        }
                                    }
                                }
                                if (started) {
                                    if (closeMorphToken == closeToken) closeMorphToken = -1
                                    finishingMorphToken = closeToken
                                } else {
                                    if (closeMorphToken == closeToken) closeMorphToken = -1
                                    syncStrip()
                                    afterMotion(atMs)
                                }
                            }
                        } else {
                            afterMotion(atMs)
                        }
                    }
                }
            }
            is EdgeGestures.Action.SlideStart -> if (sheetAlive()) {
                val openToken = openMorphToken
                if (sheetLaunching && openToken >= 0 && touchLastY < touchDownY - 4f && iconOpen.grabOpenToClose(openToken, atMs)) {
                    openInterruptActive = true
                    driving = true
                    val dxPx = (touchLastX - touchDownX) * geometry.fitX
                    val dyUpPx = (touchDownY - touchLastY) * geometry.fitY
                    iconOpen.updateInterruptFinger(openToken, dxPx, dyUpPx, atMs)
                } else if (!sheetLaunching) {
                    slideStart(a.x, atMs)
                }
            }
            is EdgeGestures.Action.SlideMove -> if (sheetAlive()) {
                if (openInterruptActive && openMorphToken >= 0) {
                    val dxPx = (touchLastX - touchDownX) * geometry.fitX
                    val dyUpPx = (touchDownY - touchLastY) * geometry.fitY
                    iconOpen.updateInterruptFinger(openMorphToken, dxPx, dyUpPx, atMs)
                } else if (!sheetLaunching) {
                    slideMove(a.x, atMs)
                }
            }
            is EdgeGestures.Action.SlideEnd -> if (sheetAlive()) {
                if (openInterruptActive) {
                    driving = false
                    openInterruptActive = false
                    finishOpenInterrupt(touchLastY)
                } else if (!sheetLaunching) {
                    slideEnd(a.x, atMs)
                }
            }
            // The dome, turned any way: allowed mid-open once past 35% arrival (flagship parallel interaction).
            is EdgeGestures.Action.RoamStart -> if (sheetAlive() && !sheetLaunching) {
                val at = motion.interactiveAt(atMs)
                setPressed(-1)
                motion.resume(atMs)
                domeHeld = at != null && motion.heading && !sheetLocked && PortalSheet.scroll(at) < 0.5f
                if (domeHeld) {
                    dropChoice()
                    stopAnim()
                    dome.grab(a.x, a.y, atMs)
                    shellSheet?.domeAt(dome.drag(a.x, a.y, atMs))
                } else afterMotion(atMs)
            }
            is EdgeGestures.Action.RoamMove -> if (domeHeld && sheetAlive()) shellSheet?.domeAt(dome.drag(a.x, a.y, atMs))
            is EdgeGestures.Action.RoamEnd -> if (domeHeld) {
                domeHeld = false
                if (sheetAlive()) { dome.release(a.x, a.y, atMs); if (dome.settling) startAnim() }
            }
            is EdgeGestures.Action.Tap -> {
                setPressed(-1)
                if (sheetAlive()) tap(a.x, a.y, atMs)
            }
            EdgeGestures.Action.Cancel -> {
                if (openInterruptActive) {
                    driving = false
                    openInterruptActive = false
                    finishOpenInterrupt(touchLastY)
                    return false
                }
                if (panelCcDragging) {
                    panelCcDragging = false
                    runCatching { events?.onPanelControlCenterRelease(0f, 0f, false, false) }
                }
                stoppedGlideOnDown = false
                setPressed(-1)
                if (sheetAlive()) steady(atMs)
            }
            EdgeGestures.Action.Back -> {
                // Our Back over the camera we opened: out of it, as the band tap does.
                if (cameraUp() && !sheetUp && guest?.onTop != true) { closeCameraFromBack("a swipe in from the edge"); return false }
                // The hold that opened the quick-app sidebar is not a Back.
                if (backChevron.blocksBack()) return false
                return PortalAction.wantsBack(guest?.onTop == true, sheetUp)
            }
            // The control centre's, taken by it before they get here (ShellControlCenter.touch).
            is EdgeGestures.Action.NoticePullStart, is EdgeGestures.Action.NoticePullMove, is EdgeGestures.Action.NoticePullEnd,
            is EdgeGestures.Action.TopPullStart, is EdgeGestures.Action.TopPullMove, is EdgeGestures.Action.TopPullEnd -> Unit
        }
        return false
    }

    /** Release of a mid-open interrupt drag: either close smoothly back into the icon or resume opening. Under [sheetLock]. */
    private fun finishOpenInterrupt(releaseY: Float) {
        val token = openMorphToken
        val session = openMorphSession
        val resumeTask = openMorphResumeTask
        if (token < 0) return
        val dyUpPx = (touchDownY - releaseY) * geometry.fitY
        val dtTotalMs = maxOf(1L, android.os.SystemClock.uptimeMillis() - touchDownAt)
        val avgVyPx = ((releaseY - touchDownY) * geometry.fitY) * (1000f / dtTotalMs.toFloat())
        val vxPx = touchVelXPx
        val vyPx = if (kotlin.math.abs(touchVelYPx) > 1f) touchVelYPx else avgVyPx
        val flingSpeed = kotlin.math.hypot(vxPx.toDouble(), vyPx.toDouble()).toFloat()
        // Forgiving upward close commit so even ultra-fast 30ms micro-flicks close cleanly every time.
        val commitClose = (dyUpPx >= 18f && vyPx <= 220f) || vyPx <= -260f || (dyUpPx >= 12f && flingSpeed >= 800f && vyPx <= 220f)
        if (commitClose) {
            val commitSeq = ++launchSeq
            interruptCommitSeq = commitSeq
            openMorphToken = -1
            openMorphResumeTask = -1
            finishingMorphToken = token
            // Release drawer immediately so the user can tap again right away (even while the icon is still flying back!)
            sheetLaunching = false
            gestures?.launching = false
            motion.snapOpen(PortalSheet.OPEN)
            shellSheet?.position(PortalSheet.OPEN)
            val velF = ((-vyPx) / (geometry.heightPx * 0.55f)).coerceIn(0f, 12f)
            val started = iconOpen.finishInterruptClose(
                token,
                vxPx,
                vyPx,
                velF,
                onLandedBeforeHide = {
                    synchronized(sheetLock) {
                        if (finishingMorphToken == token) finishingMorphToken = -1
                        if (session == sheetSession && sheetUp && openMorphToken < 0) {
                            shellSheet?.contentBlur(0f)
                            shellSheet?.hiddenApp(-1)
                        }
                    }
                },
            ) {
                synchronized(sheetLock) { if (finishingMorphToken == token) finishingMorphToken = -1 }
                synchronized(placing) {
                    // Only clean up if the user hasn't already started another launch since this close committed!
                    if (launchSeq == commitSeq && sheetUp) {
                        val cur = guest
                        if (cur != null && cur.onPrivate) {
                            if (resumeTask >= 0 && cur.task == resumeTask) {
                                markOnTop(cur.task, false)
                                privateDisplay?.show(false)
                                privateDisplay?.resetClose(restore = true)
                                chromeHide()
                            } else {
                                dropGuest("open interrupted by user close")
                            }
                        }
                    }
                }
                syncSheetGuest()
            }
            if (!started) {
                if (finishingMorphToken == token) finishingMorphToken = -1
                shellSheet?.contentBlur(0f)
                shellSheet?.hiddenApp(-1)
            }
        } else {
            val velF = ((-vyPx) / (geometry.heightPx * 0.55f)).coerceIn(-12f, 0f)
            iconOpen.cancelInterruptToOpen(token, vxPx, vyPx, velF)
        }
    }

    /**
     * The pull that opens the sheet: no keyguard check, nothing started — it is our own
     * layer. Not over the camera we opened ([cameraUp]: the back is the camera's then). Under
     * [sheetLock].
     */
    private fun openSheet(y: Float, atMs: Long, closeGuest: Boolean = false) {
        // Over the camera we opened, the pull is the way out of it, as it is out of everything
        // else here — not nothing: with Xiaomi's edge swipe not taking it on some phones, the band
        // tap was the only way back to the clock, and nobody could know of it (a user, 2026-11-09).
        if (cameraUp()) { closeCameraFromBack("the portal's pull"); return }
        // The panel's control centre down: this pull is the swipe up closing it, which Xiaomi's
        // bottom window kept from the panel. Track the finger 1:1 like opening; no sheet.
        if (panelControlCenter && guest?.sheetOnTop != true) {
            panelCcDragging = true
            panelCcLastY = y
            panelCcLastAt = atMs
            panelCcVelocity = 0f
            runCatching { events?.onPanelControlCenterDrag(y - touchDownY, false) }
            return
        }
        if (!pullOpens()) { Log.i(TAG, "portal sheet: the panel is guarded (lock slider / always-on / control centre) — no sheet over it"); return }
        // Over a guest: its control centre or notifications down take the pull, not the sheet.
        if (controlCenter.isUp || notices.isUp) return
        val s = sheetOrNull() ?: return
        s.prepareOpen()
        lockPrompt = false
        sheetLocked = backLockedSaid()
        prepareFaceCheck()
        refreshLockKind()
        clearLockInput()
        if (sheetLocked) pushLock(s) else s.lock(null)
        val closing = closeGuest && guest?.onTop == true
        val closingGuest = if (closing) guest else null
        sheetCleanDrawer = closing
        sheetStaticDrawer = false
        closeMorphToken = -1
        openMorphToken = -1
        finishingMorphToken = -1
        openMorphResumeTask = -1
        openInterruptActive = false
        sheetLaunching = false
        gestures?.launching = false
        cleanDrawerPkg = closingGuest?.pkg
        cleanDrawerTask = closingGuest?.task ?: -1
        cleanCloseAtRest = false
        sheetClosePending = closing
        s.staticArrival(false)
        s.contentBlur(0f)
        privateDisplay?.resetClose(restore = true)
        syncSheetGuest()
        val closingLoc = if (closing && !sheetLocked) closingGuest?.let { drawerIconLocation(it.pkg) } else null
        if (closing && !sheetLocked) {
            val target = closingGuest?.let { drawerIconRect(it.pkg, progress = 1f) }
            val pd = privateDisplay
            if (closingGuest != null && pd != null && target != null) {
                // Ensure pd.shown is true for the on-top guest before beginning the close gesture.
                pd.show(true)
                if (pd.beginCloseGesture(target)) {
                    sheetStaticDrawer = true
                    s.staticArrival(true)
                    s.contentBlur(1f)
                    val closingIdx = portalApps.packages.indexOf(closingGuest.pkg)
                    if (closingIdx >= 0) s.hiddenApp(closingIdx)
                    val token = iconOpen.beginClose(
                        target,
                        pd,
                        guestIconOf(closingGuest.pkg),
                        onBlur = { b -> shellSheet?.contentBlur(b) },
                        // Hide CameraStrip's static black only AFTER Z_CLOSE_BG has latched its own full-screen black buffer!
                        onBgReady = { if (pd.area.left > 0) strip.setStripBackground(false) },
                        // Hold close at full screen for the ~12ms until ShellSheet posts its first blurred frame -> zero clock flash!
                        drawerReady = { s.firstFrameDrawn },
                    )
                    closeMorphToken = token
                    val dxPx = (touchLastX - touchDownX) * geometry.fitX
                    val dyUpPx = (touchDownY - y) * geometry.fitY
                    iconOpen.updateCloseFinger(token, dxPx, dyUpPx, atMs)
                }
            }
        }
        motion.reset()
        motion.setDetents(PortalSheet.detents(sheetGuestOnTop), atMs)
        motion.grab(touchDownY, touchDownAt)
        motion.drag(y, atMs)
        pager.reset()
        sheetLayout().let { pager.stride = it.pageStride; pager.pages = it.pages }
        val startPage = closingLoc?.first ?: 0
        if (startPage > 0) pager.jump(startPage)
        slide = PortalSheet.Swipe.NONE
        sheetUp = true
        beginPending = true
        driving = true
        gestures?.sheet = true
        dropChoice()
        pressed = -1
        s.page(startPage.toFloat())
        s.sliderDrag(null)
        s.position(motion.position(atMs))
        pokePanel()
        // The slider's thumb stands at the display's own density for an app without one:
        // read, if it has not been yet (a panel this service adopted, say), off this thread.
        if (sheetGuestOnTop != null && densityDefault == null) {
            runCatching { densityWorker.execute { syncDensity("the DPI slider wants the display's own") } }
        }
        beginOnClock(s)
    }

    /** The sheet brought up on [sheetClock], now that it is set to rise. Under [sheetLock]. */
    private fun beginOnClock(s: ShellSheet) {
        val opening = sheetSession
        sheetClock.execute {
            val p = synchronized(sheetLock) {
                if (!sheetUp || !beginPending || opening != sheetSession) return@execute
                motion.position(android.os.SystemClock.uptimeMillis())
            }
            val ok = runCatching { s.begin(p) }.getOrElse { Log.w(TAG, "portal sheet: begin threw: ${it.message}"); false }
            synchronized(sheetLock) {
                if (opening != sheetSession) return@execute
                beginPending = false
                if (!ok && sheetUp) {
                    Log.i(TAG, "portal sheet: could not come up — the pull does nothing")
                    sheetDown()
                } else if (sheetUp) {
                    // Let go while it was coming up: the settle already began.
                    afterMotion(android.os.SystemClock.uptimeMillis())
                }
            }
        }
    }

    /**
     * The panel's lock slider, pocket lock or always-on is up (RearActivity says so through
     * the app process: [setPanelGuarded]). Over the panel a pull then opens nothing.
     */
    @Volatile private var panelGuarded = false

    /** The panel's control centre is down (IRearService.setPanelControlCenter). */
    @Volatile private var panelControlCenter = false
    private var panelCcDragging = false
    private var panelCcTopOpening = false
    private var panelCcLastY = 0f
    private var panelCcLastAt = 0L
    private var panelCcVelocity = 0f

    // -- screenshots and recordings of the back --------------------------------------------
    //
    // The control centre's two tiles (ControlCenterLayout.SHOT, RECORD), on the panel's and on the
    // one over a guest. Made here, by the shell — screencap and screenrecord of the rear's own
    // display (its physical id, as the cover's capture) — into the app's own external files, and
    // handed to the app, which puts them in the gallery (CaptureStore). The control centre goes
    // first, so it is not in the picture; the recording's pill is left out of it (RecordPill).

    private val captureWorker by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { r -> guardedThread("back-capture", r) }
    }
    /** The recording's screenrecord, and where it writes; 0 with none running. */
    @Volatile private var recordPid = 0
    @Volatile private var recordPath: String? = null
    private val recordPill by lazy { RecordPill(rearLayerStack(), geometry) }
    private val shotPolaroid by lazy { ShotPolaroid(rearLayerStack(), geometry) { runCatching { notices.lookNow() }.getOrNull() } }
    /** A finger on the polaroid, owned from its landing: on its bin, or dragging the card. Under [sheetLock]. */
    @Volatile private var binOwns = false
    private var shotDragging = false
    private var shotDownX = 0f
    private var shotLastX = 0f
    private var shotLastAt = 0L
    private var shotSpeed = 0f

    /**
     * A finger on the screenshot's polaroid (ShotPolaroid): its bin tapped bins the screenshot; the
     * card dragged right and let go goes away (the screenshot kept). True when it was the polaroid's.
     * Under [sheetLock].
     */
    private fun binTouch(e: RearTouches.Event): Boolean {
        if (!binOwns) {
            if (e !is RearTouches.Down) return false
            shotDragging = when {
                shotPolaroid.binAt(e.x, e.y) -> false
                shotPolaroid.cardAt(e.x, e.y) -> true
                else -> return false
            }
        }
        when (e) {
            is RearTouches.Down -> {
                binOwns = true
                shotDownX = e.x; shotLastX = e.x; shotLastAt = e.atMs; shotSpeed = 0f
            }
            is RearTouches.Move -> if (shotDragging) {
                val ms = (e.atMs - shotLastAt).coerceAtLeast(1L)
                shotSpeed = 0.6f * ((e.x - shotLastX) / ms) + 0.4f * shotSpeed
                shotLastX = e.x; shotLastAt = e.atMs
                shotPolaroid.drag(e.x - shotDownX)
            }
            is RearTouches.Up -> {
                binOwns = false
                if (shotDragging) {
                    // A finger that stopped before lifting is not flicking.
                    shotPolaroid.release(if (e.atMs - shotLastAt > 80L) 0f else shotSpeed)
                } else if (shotPolaroid.binAt(e.x, e.y)) {
                    shellHaptic(HapticCue.CLICK)
                    shotPolaroid.bin()
                    Log.i(TAG, "capture: the screenshot binned")
                    runCatching { events?.onDeleteLastShot() }
                }
            }
        }
        return true
    }

    /** A finger on the pill, owned from its landing: where it landed and where the pill was, and whether it moved. Under [sheetLock]. */
    @Volatile private var pillOwns = false
    private var pillDownX = 0f
    private var pillDownY = 0f
    private var pillFrom = 0 to 0
    private var pillMoved = false

    override fun capture(record: Boolean) {
        runCatching { captureWorker.execute { if (record) toggleRecording() else screenshot() } }
    }

    /** Where captures are made: the shell's own space; each is handed to the app open ([handOver]), then gone. */
    private fun captureDir(): String = "/data/local/tmp/newrearui-captures"

    /** [path] handed to the app open (it copies it to the gallery), and gone from here: an open file outlives its name. */
    private fun handOver(path: String, video: Boolean) {
        val f = java.io.File(path)
        runCatching {
            android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                events?.onCaptured(pfd, video) ?: Log.w(TAG, "capture: nobody to hand it to")
            }
        }.onFailure { Log.w(TAG, "capture: not handed over: ${it.message}") }
        f.delete()
    }

    /** The control centres out of the way of a capture, and long enough for them to have gone. On [captureWorker]. */
    private fun clearForCapture(why: String) {
        controlCenter.closeNow(why)
        runCatching { events?.onPanelCloseControlCenter() }
        Thread.sleep(CAPTURE_CLEAR_MS)
    }

    private fun screenshot() {
        val id = rearPhysicalId() ?: run { Log.w(TAG, "capture: no physical id for the rear"); return }
        clearForCapture("a screenshot")
        val dir = captureDir()
        val path = "$dir/shot_${System.currentTimeMillis()}.png"
        val said = exec("mkdir -p $dir && screencap -d $id -p $path && echo ok")
        if (!said.endsWith("ok")) { Log.w(TAG, "capture: screencap failed: ${said.take(120)}"); return }
        Log.i(TAG, "capture: the back's screenshot made")
        // Shown as taken (ShotPolaroid), from the file itself, before it is handed over and gone.
        runCatching { android.graphics.BitmapFactory.decodeFile(path) }.getOrNull()?.let { shotPolaroid.play(it) }
        handOver(path, video = false)
    }

    private val recordLock = Any()
    @Volatile private var recordStopping = false
    @Volatile private var recordWatchThread: Thread? = null
    @Volatile private var frontLockWatchThread: Thread? = null

    /** A recording started, or the one running stopped. On [captureWorker]. */
    private fun toggleRecording() {
        synchronized(recordLock) {
            if (recordPid > 0) {
                stopRecording("its tile")
                return
            }
            val id = rearPhysicalId() ?: run { Log.w(TAG, "capture: no physical id for the rear"); return }
            clearForCapture("a recording")
            val dir = captureDir()
            val path = "$dir/rec_${System.currentTimeMillis()}.mp4"
            val pid = exec("mkdir -p $dir && (screenrecord --display-id $id --time-limit $RECORD_SECONDS $path >/dev/null 2>&1 & echo \$!)")
                .lines().lastOrNull()?.trim()?.toIntOrNull()
            if (pid == null || pid <= 0) { Log.w(TAG, "capture: screenrecord did not start"); return }
            recordPid = pid
            recordStopping = false
            recordPath = path
            recordPill.show(android.os.SystemClock.uptimeMillis())
            controlCenter.lockChanged()
            runCatching { events?.onRecording(true) }
            Log.i(TAG, "capture: recording the back (pid $pid, at most $RECORD_SECONDS s)")
            recordWatchThread = guarded {
                while (exec("kill -0 $pid 2>/dev/null && echo up") == "up") Thread.sleep(RECORD_POLL_MS)
                finishRecording(pid)
            }.apply { isDaemon = true; name = "record-watch"; start() }
        }
    }

    /** The recording asked to stop: screenrecord finishes its file on an interrupt. Any thread. */
    private fun stopRecording(why: String) {
        val pid = synchronized(recordLock) {
            if (recordPid <= 0 || recordStopping) return
            recordStopping = true
            recordPid
        }
        Log.i(TAG, "capture: recording stopped — $why")
        exec("kill -INT $pid")
    }

    /** The recording's process gone: the pill down, the tile dark, the file to the gallery. */
    private fun finishRecording(pid: Int) {
        val path = synchronized(recordLock) {
            if (recordPid != pid) return
            recordPid = 0
            recordStopping = false
            recordPath.also { recordPath = null }
        }
        recordPill.hide()
        controlCenter.lockChanged()
        runCatching { events?.onRecording(false) }
        Thread.sleep(RECORD_SETTLE_MS)
        if (path != null) handOver(path, video = true)
    }

    /**
     * A finger on the recording's pill, before anything else reads it: dragged, the pill follows;
     * tapped, the recording stops. True when it was the pill's. Under [sheetLock].
     */
    private fun pillTouch(e: RearTouches.Event): Boolean {
        if (!pillOwns && (e !is RearTouches.Down || !recordPill.contains(e.x, e.y))) return false
        when (e) {
            is RearTouches.Down -> {
                pillOwns = true
                pillDownX = e.x; pillDownY = e.y
                pillFrom = recordPill.position
                pillMoved = false
            }
            is RearTouches.Move -> {
                val dx = e.x - pillDownX
                val dy = e.y - pillDownY
                if (!pillMoved && kotlin.math.hypot(dx, dy) > EdgeGestures.SLOP) pillMoved = true
                if (pillMoved) recordPill.moveTo(pillFrom.first, pillFrom.second, dx, dy)
            }
            is RearTouches.Up -> {
                pillOwns = false
                // Tapped: it fades at once, as the recording is finished off behind it.
                if (!pillMoved) {
                    shellHaptic(HapticCue.CONFIRM)
                    recordPill.hide()
                    runCatching { captureWorker.execute { stopRecording("its pill") } }
                }
            }
        }
        return true
    }

    override fun askBackCode() {
        openLockPrompt("the panel's control centre")
    }

    // ---- three fingers up the front: a piece of it to the back (ThreeUp) ----
    @Volatile private var frontSwipe = false
    private val frontWatch = java.util.concurrent.atomic.AtomicReference<Process?>(null)
    @Volatile private var frontShotAt = 0L

    override fun setFrontSwipe(on: Boolean) {
        if (frontSwipe == on && (!on || frontWatch.get() != null)) return
        frontSwipe = on
        runCatching { captureWorker.execute { if (on) startFrontWatch() else stopFrontWatch() } }
    }

    private fun stopFrontWatch() {
        frontWatch.getAndSet(null)?.let { runCatching { it.destroy() } }
    }

    /** The front touchscreen read for the swipe, for as long as the switch is on. On [captureWorker]. */
    private fun startFrontWatch() {
        stopFrontWatch()
        val device = ThreeUp.frontDevice(exec("getevent -pl"))
        if (device == null) { Log.w(TAG, "front swipe: no front touchscreen in getevent — no three-finger swipe"); return }
        val (path, maxY) = device
        val proc = try {
            ProcessBuilder("sh", "-c", "exec getevent $path").redirectErrorStream(true).start()
        } catch (e: Exception) { Log.w(TAG, "front swipe: getevent failed: ${e.message}"); return }
        frontWatch.set(proc)
        Log.i(TAG, "front swipe: watching $path for three fingers up")
        guarded {
            val swipe = ThreeUp(maxY)
            try {
                proc.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (!swipe.feed(line, android.os.SystemClock.elapsedRealtime())) continue
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - frontShotAt < FRONT_SHOT_GAP_MS) continue
                        frontShotAt = now
                        runCatching { captureWorker.execute { frontShot() } }
                    }
                }
            } catch (_: Exception) {
            } finally {
                frontWatch.compareAndSet(proc, null)
                runCatching { proc.destroy() }
            }
        }.apply { isDaemon = true; name = "front-swipe"; start() }
    }

    @Volatile private var knownFrontId: String? = null

    /**
     * The front screen taken, handed to the app, and its cutting screen opened over it. On [captureWorker].
     *
     * AS FAST AS IT CAN BE MADE (the owner, 2026-11-19: "pretty slow"): the screen's pixels as they
     * are, not a PNG — packing one took most of a second — and nothing asked of the system first:
     * which display is asked once and kept, and whether the phone is locked is the cutting
     * screen's to see (it closes itself). A PNG only where the pixels are not plain 8-bit ones.
     */
    private fun frontShot() {
        val ev = events ?: run { Log.w(TAG, "front swipe: nobody to hand the screen to"); return }
        val began = android.os.SystemClock.elapsedRealtime()
        val id = knownFrontId ?: DisplayDump.physicalId(exec("dumpsys display | grep -E 'mDisplayId=|mPrimaryDisplayDevice='"), 0)?.also { knownFrontId = it }
        val dir = captureDir()
        val path = "$dir/front_${System.currentTimeMillis()}.raw"
        val which = if (id != null) "-d $id " else ""
        var said = exec("mkdir -p $dir && screencap $which$path && echo ok")
        if (!said.endsWith("ok")) { Log.w(TAG, "front swipe: screencap failed: ${said.take(120)}"); return }
        val f = java.io.File(path)
        // Its head: width, height, and the pixels' kind — 1 is four plain bytes a pixel.
        val plain = runCatching {
            java.io.RandomAccessFile(f, "r").use { r ->
                val head = ByteArray(12); r.readFully(head)
                java.nio.ByteBuffer.wrap(head).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(8) == 1
            }
        }.getOrDefault(false)
        if (!plain) {
            said = exec("screencap $which-p $path && echo ok")
            if (!said.endsWith("ok")) { Log.w(TAG, "front swipe: screencap (png) failed: ${said.take(120)}"); f.delete(); return }
        }
        val handed = runCatching {
            android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { ev.onFrontShot(it) }
        }.onFailure { Log.w(TAG, "front swipe: not handed over: ${it.message}") }.isSuccess
        f.delete()
        if (!handed) return
        val taken = android.os.SystemClock.elapsedRealtime() - began
        exec("am start --display 0 --activity-no-animation -n ${shellQuote("$PKG/com.newrearui.launcher.ui.CropActivity")}")
        Log.i(TAG, "front swipe: the front taken in $taken ms (${if (plain) "raw" else "png"}), the cutting screen opened ${android.os.SystemClock.elapsedRealtime() - began} ms after the swipe")
    }

    override fun setPanelControlCenter(up: Boolean) {
        panelControlCenter = up
        if (up && !notices.isSideAnimating) notices.closeNow("panel control centre opened", bannerLeaves = true)
    }

    override fun prepareIdle() {
        if (!guestOnTop() && !dozing) closeSheetNow("panel timeout", bannerLeaves = true)
    }

    override fun openNoticesBySlide(dir: Float) {
        if ((panelAod && guest?.onTop != true) || dozing || pocketed || sheetUp || beginPending || cameraUp()) return
        notices.openBySlide(dir)
    }

    override fun addPortalTile(): Boolean {
        val cmp = "$PKG/${com.newrearui.launcher.service.PortalTileService::class.java.name}"
        return try {
            val p = ProcessBuilder("sh", "-c", "cmd statusbar add-tile ${shellQuote(cmp)}")
                .redirectErrorStream(true).start()
            val out = BufferedReader(InputStreamReader(p.inputStream)).use { it.readText() }
            val code = p.waitFor()
            val ok = com.newrearui.launcher.service.PortalTileAdd.accepted(code, out)
            if (!ok) Log.w(TAG, "add tile refused (exit $code): ${out.trim().take(200)}")
            ok
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (e: Exception) {
            Log.e(TAG, "add tile failed", e)
            false
        }
    }

    private fun releaseAodHoldLocked() {
        if (!aodLockHeld) return
        aodLock.release()
        aodLockHeld = false
        Log.i(TAG, "always-on: released display wake lock")
    }

    private fun syncAodHoldLocked(display: Int = rearDisplay()) {
        val g = guest
        val guestActive = g != null && g.onTop && !g.hiddenOnFront
        val want = panelAod && !dozing && !pocketed && !guestActive && display >= 0
        if (want) {
            if (!aodLockHeld && aodLock.acquire(display)) {
                aodLockHeld = true
                Log.i(TAG, "always-on: holding display $display wake lock")
            }
        } else {
            releaseAodHoldLocked()
        }
    }

    private fun syncAodHold() {
        synchronized(holdLock) { syncAodHoldLocked() }
    }

    override fun setPanelAod(aod: Boolean) {
        if (panelAod == aod) return
        panelAod = aod
        if (aod) {
            // AOD deliberately retains a display hold, so setDozing(true) may never arrive.
            synchronized(lockGuard) { rearLock.dark() }
            closeSheetNow("AOD entered", bannerLeaves = true)
            syncBackLock()
        }
        syncAodHold()
        syncStrip()
        syncTouchWatch()
    }

    override fun setPanelGuarded(guarded: Boolean) {
        if (panelGuarded == guarded) return
        panelGuarded = guarded
        if (guarded) {
            coverShown = false
            if (sheetUp && sheetLocked && !lockPrompt) {
                closeSheetNow("panel guarded by wake slider", bannerLeaves = false)
            }
        }
        Log.i(TAG, if (guarded) "portal: the panel is guarded — no sheet over it" else "portal: the panel is open again")
    }

    /**
     * The camera we opened is (as far as we know) the rear's top app: launched and not yet
     * seen closed, or its band-tap watch running. No sheet over it — the back is the camera's.
     * Bound in time either way: never longer than a band-tap watch may run ([BAND_WATCH_MS]),
     * so a close nobody saw cannot keep the sheet away for good.
     */
    private fun cameraUp() = !dozing && (bandTaps != null || cameraLaunched) &&
        android.os.SystemClock.elapsedRealtime() - cameraLaunchedAt < BAND_WATCH_MS

    private val pokeWorker by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { r -> guardedThread("portal-poke", r) }
    }
    @Volatile private var lastPokeAt = 0L

    /**
     * The sheet up over our PANEL: its blocker keeps every touch from the panel, whose sleep
     * countdown (RearActivity.AWAKE_MS) would then run out under it — the rear dozing, the
     * sheet shut. So each opening and each touch on the sheet re-arms it, by a broadcast
     * scoped to our package, at most once a second, off the touch thread. Over a guest on
     * top nothing: the panel is behind, and its sleep there is already not the rear's.
     */
    private fun pokePanel() {
        if (sheetGuestOnTop == true) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastPokeAt < POKE_EVERY_MS) return
        lastPokeAt = now
        // Through the app (IRearEvents): the panel's receiver takes only the app — see hide().
        runCatching { pokeWorker.execute { if (events?.let { runCatching { it.onPanelPoke() }.isSuccess } != true) Log.w(TAG, "portal: no app to pass the poke on — the panel's sleep not re-armed") } }
    }

    /** Whether a bottom pull may open the sheet now: [PortalAction.sheetOpens]. */
    private fun pullOpens() = PortalAction.sheetOpens(panelGuarded, guest?.sheetOnTop == true && !lockVeiled)

    /** Up, or on its way up; a sheet whose layers went is put down here. Under [sheetLock]. */
    private fun sheetAlive(): Boolean {
        if (!sheetUp) return false
        if (beginPending || shellSheet?.up == true) return true
        Log.w(TAG, "portal sheet: its layers are gone — shut")
        sheetDown()
        return false
    }

    /** The sheet's boxes as they are now: the grid, the pinned apps, the guest. */
    private fun sheetLayout() =
        // Laid out where the sheet draws it: right of the lenses it was made with.
        PortalSheet.layout(portalGrid, portalApps.visibleCount, sheetGuestOnTop, shellSheet?.lensRight ?: geometry.cutoutUnits, portalApps.pinnedCount)

    /**
     * What a finger landing at [x], [y] on the sheet at rest at [at] shows pressed: a
     * button, the slider's value, its thumb (only a finger on the thumb itself), or nothing.
     */
    private fun pressOf(layout: PortalSheet.Layout, x: Float, y: Float, at: Float) =
        if (sheetLocked) when (lockMode()) {
            BackLock.Kind.PASSWORD -> PortalSheet.kbKeyAt(PortalSheet.keyboard(shellSheet?.lensRight ?: geometry.cutoutUnits, kbPage), x, y)
            BackLock.Kind.PATTERN -> -1
            else -> PortalSheet.keyAt(keypadNow(), x, y, shellSheet?.lensRight ?: geometry.cutoutUnits)
        }.let { if (it < 0) -1 else PortalSheetPainter.PRESS_KEY + it }
        else when (val hit = PortalSheet.hit(layout, x, y, PortalSheet.scroll(at), pager.position(android.os.SystemClock.uptimeMillis()))) {
            is PortalSheet.Hit.App -> PortalSheetPainter.PRESS_APP + hit.index
            is PortalSheet.Hit.Button -> hit.index
            PortalSheet.Hit.SliderValue -> PortalSheetPainter.PRESS_VALUE
            PortalSheet.Hit.WidthValue -> PortalSheetPainter.PRESS_WIDTH_VALUE
            is PortalSheet.Hit.Rotation -> PortalSheetPainter.PRESS_ROTATION + hit.turns
            PortalSheet.Hit.Width -> {
                val track = layout.width?.track
                val pkg = sliderGuest()
                if (track != null && pkg != null && kotlin.math.abs(x - PortalSheet.widthX(track, geometry, portalWidth[pkg])) <= PortalSheet.THUMB / 2) PortalSheetPainter.PRESS_WIDTH_THUMB else -1
            }
            PortalSheet.Hit.Toggle -> PortalSheetPainter.PRESS_TOGGLE
            PortalSheet.Hit.Slider -> {
                val track = layout.slider?.track
                val pkg = sliderGuest()
                if (track != null && pkg != null && PortalSheet.onThumb(track, thumbOf(pkg), x)) PortalSheetPainter.PRESS_THUMB else -1
            }
            else -> -1
        }

    private fun setPressed(i: Int) {
        if (pressed == i) return
        pressed = i
        shellSheet?.press(i)
    }

    /** A sheet a finger held but did not move, let go: on to where it was going, or still where it stands. Under [sheetLock]. */
    private fun steady(atMs: Long) {
        if (motion.phase == SheetMotion.Phase.HELD) { motion.resume(atMs); afterMotion(atMs) }
    }

    /**
     * A tap: on the settled sheet a choice — the app (its launch once the sheet is down),
     * a button ([onSheetButton]), a page's dot, the slider's track off its thumb (the DPI
     * there, applied; on the thumb nothing — one step is a few pixels) or its value
     * (Default), and off the sheet's boxes a shut; on a sheet still moving, it carries on
     * where it was going. Under [sheetLock].
     */
    private fun tap(x: Float, y: Float, atMs: Long, multiTapOnly: Boolean = false) {
        val at = motion.interactiveAt(atMs)
        if (at == null || !motion.heading) {
            if (!multiTapOnly) { motion.resume(atMs); afterMotion(atMs) }
            return
        }
        if (sheetLocked) { if (!multiTapOnly) lockTap(x, y, atMs); return }
        // The lock is still leaving: what is under it is not there to tap yet.
        if (atMs < unlockingUntil) { if (!multiTapOnly) steady(atMs); return }
        val apps = portalApps
        val onTop = sheetGuestOnTop
        val layout = sheetLayout()
        val stoppedGlide = if (multiTapOnly) false else stoppedGlideOnDown
        if (!multiTapOnly) stoppedGlideOnDown = false
        val closingNow = sheetClosePending || closeMorphToken >= 0 || finishingMorphToken >= 0 || iconOpen.isClosingActive()
        // While an app is already opening, ONLY allow Vivo-style rapid/multitouch switching while
        // the opening card is still early (before it gets too far into opening -> then must swipe up!).
        val multiTapSwitch = !closingNow && sheetLaunching
        if (multiTapSwitch && !iconOpen.canMultiTapSwitch()) return
        // Compensate for live arrivalShift so mid-opening taps land on the exact icon under the finger.
        val liveProgress = PortalSheet.progress(at)
        val liveShift = if (sheetStaticDrawer) 0f else PortalSheet.arrivalShift(liveProgress)
        val liveY = y - liveShift
        val flat = PortalSheet.hit(layout, x, liveY, PortalSheet.scroll(at), pager.position(atMs))
        // On the dome the apps are its tiles, where the grid's cells would have been or not.
        val onDome = portalDome && PortalSheet.scroll(at) < 0.5f && PortalDome.area(layout).contains(x, liveY)
        if (onDome && (dome.settling || stoppedGlide)) {
            if (!multiTapOnly) { shellSheet?.domeAt(dome.stop(atMs)); steady(atMs) }
            return
        }
        // The sheet's own buttons stand over the dome, and are themselves.
        val hit = if (!onDome || flat is PortalSheet.Hit.Button) flat else
            PortalDome.hit(PortalDome.tiles(PortalDome.area(layout), layout.count, dome.pose(atMs), portalDomeScale), x, liveY)?.let { PortalSheet.Hit.App(it) } ?: PortalSheet.Hit.Blank
        if (multiTapOnly && hit !is PortalSheet.Hit.App) return
        when (hit) {
            is PortalSheet.Hit.App -> {
                // Still gliding: this finger stopped the apps where they are, and opens nothing —
                // the cell under it is not where it was when the finger set off.
                if (pager.settling || stoppedGlide) {
                    if (!multiTapOnly) { shellSheet?.page(pager.stop(atMs)); steady(atMs) }
                    return
                }
                val pkg = if (hit.index in 0 until apps.visibleCount) apps.packages.getOrNull(hit.index) else null
                // While closing an app: block Vivo multi-tap switching to OTHER apps ("when closing u also cant do it"),
                // while still allowing rapid re-tap of the SAME 1 app being closed so spam open/close on 1 app works!
                if (closingNow) {
                    val closingIdx = iconOpen.closingAppIndex()
                    val sameClosingApp = (closingIdx >= 0 && closingIdx == hit.index) ||
                        (cleanDrawerPkg != null && cleanDrawerPkg == pkg)
                    if (!sameClosingApp) return
                }
                // The guest's own icon opens nothing new: see PortalAction.appTap.
                val tapped = pkg?.let { PortalAction.appTap(it, sliderGuest(), onTop) }
                val iconRectPanel = if (pkg != null) {
                    appIconRect(layout, hit.index, PortalSheet.scroll(at), pager.position(atMs), onDome, x, liveY, atMs)?.apply {
                        offset(0f, liveShift)
                    }
                } else null
                val iconRectPx = iconRectPanel?.let { panelIconToRearPx(it) }
                when (tapped) {
                    PortalAction.AppTap.SHUT -> { Log.i(TAG, "portal sheet: $pkg is the guest already — only shut"); shutSheet(atMs, null) }
                    PortalAction.AppTap.RESUME -> {
                        val pd = privateDisplay
                        val g = guest
                        if (iconRectPx != null && g != null && g.onPrivate && pd != null && pd.displayId == g.privateDisplay && pd.rotation.turns == 0) {
                            Log.i(TAG, "portal sheet: $pkg is the guest, behind — Resume from icon")
                            val myLaunch = ++launchSeq
                            sheetLaunching = true
                            gestures?.launching = true
                            val launchSession = sheetSession
                            val iconBmp = apps.icon(hit.index)
                            steady(atMs)
                            guarded {
                                var liveToken = -1
                                try {
                                    synchronized(placing) {
                                        if (launchSeq != myLaunch) return@synchronized
                                        val cur = guest
                                        if (cur == null || cur.task != g.task || cur.privateDisplay != pd.displayId) return@synchronized
                                        if (pd.prepareOpenFromIcon(iconRectPx)) {
                                            markOnTop(cur.task, true)
                                            wake(if (placedDisplayId >= 0) placedDisplayId else Panel.DISPLAY_ID)
                                            stripFor()
                                            val token = iconOpen.beginLiveOpen(
                                                iconRectPx,
                                                pd,
                                                iconBmp,
                                                onBlur = { b -> shellSheet?.contentBlur(b) },
                                                onFirstFramePosted = { shellSheet?.hiddenApp(hit.index) },
                                            ) {
                                                synchronized(sheetLock) {
                                                    if (openMorphToken == liveToken) openMorphToken = -1
                                                    if (sheetUp && sheetSession == launchSession) {
                                                        afterShut = { pd.finishOpenToAppLayer() }
                                                        sheetDown(forReveal = true)
                                                    } else {
                                                        pd.finishOpenToAppLayer()
                                                    }
                                                }
                                                syncSheetGuest()
                                            }
                                            liveToken = token
                                            synchronized(sheetLock) {
                                                if (sheetSession == launchSession && sheetUp && launchSeq == myLaunch) {
                                                    openMorphToken = token
                                                    openMorphSession = launchSession
                                                    openMorphResumeTask = cur.task
                                                    openInterruptActive = false
                                                }
                                            }
                                            val expandedOk = iconOpen.awaitExpanded(token)
                                            if (!expandedOk || iconOpen.isOpenInterrupted(token) || launchSeq != myLaunch) {
                                                Log.i(TAG, "portal sheet: $pkg resume interrupted mid-open")
                                                markOnTop(cur.task, false)
                                                chromeHide()
                                                syncSheetGuest()
                                            }
                                        }
                                    }
                                } finally {
                                    synchronized(sheetLock) {
                                        if (sheetSession == launchSession && openMorphToken == liveToken) {
                                            openMorphToken = -1
                                            openMorphResumeTask = -1
                                            openInterruptActive = false
                                            sheetLaunching = false
                                            gestures?.launching = false
                                        }
                                    }
                                }
                            }.apply { isDaemon = true; name = "portal-icon-resume"; start() }
                        } else {
                            Log.i(TAG, "portal sheet: $pkg is the guest, behind — Resume")
                            shutSheet(atMs) { onSheetButton(0, false) }
                        }
                    }
                    else -> {
                        if (pkg != null) {
                            if (iconRectPx != null) {
                                // Open or Vivo-style multitouch-switch the app icon across the full rear screen!
                                val targetArea = GuestShape.full(geometry)
                                val token = if (multiTapSwitch) {
                                    iconOpen.switchOpenTarget(
                                        iconRectPx,
                                        apps.icon(hit.index),
                                        hit.index,
                                        onHiddenAppsChanged = { set -> shellSheet?.hiddenApps(set) },
                                    ).also { switched ->
                                        if (switched < 0) return
                                    }
                                } else {
                                    if (closeMorphToken >= 0 || finishingMorphToken >= 0) {
                                        closeMorphToken = -1
                                        finishingMorphToken = -1
                                        sheetCleanDrawer = false
                                        sheetStaticDrawer = false
                                        sheetClosePending = false
                                        shellSheet?.staticArrival(false)
                                        privateDisplay?.let { pd ->
                                            hiddenLaunchDisplayId = pd.displayId
                                            syncPrivate()
                                            pd.resetClose(restore = true)
                                        }
                                    }
                                    shellSheet?.hiddenApp(-1)
                                    iconOpen.begin(
                                        iconRectPx,
                                        targetArea,
                                        apps.icon(hit.index),
                                        appIndex = hit.index,
                                        onBlur = { b -> shellSheet?.contentBlur(b) },
                                        // Hide the resting icon ONLY after frame 1 of the morph covers the slot -> zero 1-frame blink!
                                        onFirstFramePosted = { shellSheet?.hiddenApp(hit.index) },
                                        onHiddenAppsChanged = { set -> shellSheet?.hiddenApps(set) },
                                    )
                                }
                                val myLaunch = ++launchSeq
                                sheetLaunching = true
                                gestures?.launching = true
                                val launchSession = sheetSession
                                openMorphToken = token
                                openMorphSession = launchSession
                                openMorphResumeTask = -1
                                openInterruptActive = false
                                steady(atMs)
                                guarded {
                                    var launched = false
                                    try {
                                        launched = launchGuestNow(
                                            pkg,
                                            rearDisplay(),
                                            openFromIcon = iconRectPx,
                                            openSheetSession = launchSession,
                                            openOverlayToken = token,
                                            launchSeqId = myLaunch,
                                        )
                                    } finally {
                                        val interrupted = iconOpen.isOpenInterrupted(token) || launchSeq != myLaunch
                                        if (!launched && !interrupted) {
                                            iconOpen.cancel(token)
                                            shellSheet?.contentBlur(0f)
                                            shellSheet?.hiddenApp(-1)
                                        }
                                        synchronized(sheetLock) {
                                            if (sheetSession == launchSession && openMorphToken == token) {
                                                openMorphToken = -1
                                                openInterruptActive = false
                                                if (!interrupted) {
                                                    sheetLaunching = false
                                                    gestures?.launching = false
                                                }
                                            }
                                        }
                                    }
                                }.apply { isDaemon = true; name = "portal-icon-launch"; start() }
                            } else {
                                runCatching { curtain.rise() }; curtainHeld = true
                                guarded {
                                    try { launchGuestNow(pkg, rearDisplay()) } finally { releaseCurtain() }
                                }.apply { isDaemon = true; name = "portal-parallel-launch"; start() }
                                sheetDown()
                            }
                        } else {
                            shutSheet(atMs, null)
                        }
                    }
                }
            }
            is PortalSheet.Hit.Button -> {
                if (hit.index == 1) shellHaptic(HapticCue.THUD)
                // And the curtain up now, under the sheet as it goes down, as for a launch: the back
                // stays blurred from the sheet into Panel, Front, Close or Resume, not cleared
                // and blurred again (the owner, 2026-11-10).
                runCatching { curtain.rise() }; curtainHeld = true
                if (hit.index == 2) {
                    afterShut = { try { onSheetButton(hit.index, onTop ?: false) } finally { releaseCurtain() } }
                    sheetDown()
                } else {
                    shutSheet(atMs) { try { onSheetButton(hit.index, onTop ?: false) } finally { releaseCurtain() } }
                }
            }
            is PortalSheet.Hit.Page -> {
                steady(atMs)
                pager.show(hit.index, atMs)
                startAnim()
            }
            PortalSheet.Hit.Slider -> {
                steady(atMs)
                val pkg = sliderGuest() ?: return
                val track = layout.slider?.track ?: return
                val now = RearDensity.clamp(thumbOf(pkg))
                if (PortalSheet.onThumb(track, now, x)) return
                val dpi = PortalSheet.sliderDpi(track, x)
                if (dpi != now) setAppDpi(pkg, dpi)
            }
            PortalSheet.Hit.SliderValue -> {
                steady(atMs)
                val pkg = sliderGuest() ?: return
                if (portalDpi.containsKey(pkg)) setAppDpi(pkg, null)
            }
            // A tap on the width's track: that width, its box flashed; on its value: the whole.
            PortalSheet.Hit.Width -> {
                steady(atMs)
                val pkg = sliderGuest() ?: return
                val track = layout.width?.track ?: return
                val now = portalWidth[pkg]
                if (kotlin.math.abs(x - PortalSheet.widthX(track, geometry, now)) <= PortalSheet.THUMB / 2) return
                val w = PortalSheet.widthAt(track, geometry, x)
                if (w != GuestWidth.clamp(geometry, now)) { setAppWidth(pkg, w); flashWidth(w) }
            }
            PortalSheet.Hit.WidthValue -> {
                steady(atMs)
                val pkg = sliderGuest() ?: return
                if (portalWidth.containsKey(pkg)) { setAppWidth(pkg, null); flashWidth(null) }
            }
            is PortalSheet.Hit.Rotation -> {
                steady(atMs)
                val pkg = sliderGuest() ?: return
                if ((portalRotation[pkg] ?: 0) != hit.turns) setAppRotation(pkg, hit.turns)
            }
            // Shown switched at once, saved through the app, and the app relaunched in its new
            // place when the sheet is down: not under it, whose picture a cover would be of.
            PortalSheet.Hit.Toggle -> {
                val pkg = sliderGuest()
                if (pkg == null) steady(atMs)
                else {
                    // As the switch shows it. Off, one here only for this open is off for good:
                    // saved off, and the whole rear is tried, with no going back behind the lock.
                    val on = !(guest?.let { keepsRight(it) } ?: (pkg in portalConfined || defaultKeptRight(pkg)))
                    setAppConfined(pkg, on)
                    shellSheet?.keepRight(on)
                    shutSheet(atMs) {
                        synchronized(placing) {
                            if (!on) {
                                wholeRearAsked = true
                                guest?.takeIf { it.pkg == pkg && it.lockRetried }?.let { guest = it.copy(lockRetried = false) }
                            }
                            relaunchIfMoved("switched on the back")
                            wholeRearAsked = false
                        }
                    }
                }
            }
            PortalSheet.Hit.Blank -> steady(atMs)
            PortalSheet.Hit.Outside -> shutSheet(atMs, null)
        }
    }

    private fun appIconRect(
        layout: PortalSheet.Layout,
        index: Int,
        scroll: Float,
        page: Float,
        onDome: Boolean,
        x: Float,
        y: Float,
        atMs: Long,
    ): android.graphics.RectF? {
        if (onDome) {
            val t = PortalDome.tiles(PortalDome.area(layout), layout.count, dome.pose(atMs), portalDomeScale)
                .asReversed()
                .firstOrNull { it.alpha > 0.35f && PortalDome.covers(it, x, y) }
                ?: return null
            return android.graphics.RectF(t.cx - t.half, t.cy - t.half, t.cx + t.half, t.cy + t.half)
        }
        val first = kotlin.math.floor(page).toInt()
        for (p in first - 1..first + 2) {
            if (p !in 0 until layout.pages) continue
            val dx = (p - page) * layout.pageStride
            for (slot in layout.slots.indices) {
                if (layout.appAt(p, slot) == index) {
                    val ic = PortalSheet.icon(layout.slots[slot], portalNames)
                    return android.graphics.RectF(ic.left + dx, ic.top - scroll, ic.right + dx, ic.bottom - scroll)
                }
            }
        }
        return null
    }

    private fun panelIconToRearPx(iconRectPanel: android.graphics.RectF): android.graphics.RectF {
        val fx = geometry.fitX
        val fy = geometry.fitY
        val side = minOf(iconRectPanel.width() * fx, iconRectPanel.height() * fy)
        val cx = iconRectPanel.centerX() * fx
        val cy = iconRectPanel.centerY() * fy
        return android.graphics.RectF(cx - side / 2f, cy - side / 2f, cx + side / 2f, cy + side / 2f)
    }

    /** (page, slot) of [pkg] in the clean app drawer, or null when not present. */
    private fun drawerIconLocation(pkg: String): Pair<Int, Int>? {
        val apps = portalApps
        val index = apps.packages.indexOf(pkg)
        if (index < 0 || index >= apps.visibleCount) return null
        val layout = PortalSheet.layout(portalGrid, apps.visibleCount, null, shellSheet?.lensRight ?: geometry.cutoutUnits, apps.pinnedCount)
        for (p in 0 until layout.pages) {
            val slot = layout.slots.indices.firstOrNull { layout.appAt(p, it) == index }
            if (slot != null) return p to slot
        }
        return null
    }

    /**
     * The icon's drawn box in the clean app drawer (rear pixels) at [progress] of arrival:
     * with the static drawer (`progress = 1f`), this is the exact resting icon rect on its page.
     * Null when not shown.
     */
    private fun drawerIconRect(pkg: String, progress: Float = 1f): android.graphics.RectF? {
        val apps = portalApps
        val loc = drawerIconLocation(pkg) ?: return null
        val layout = PortalSheet.layout(portalGrid, apps.visibleCount, null, shellSheet?.lensRight ?: geometry.cutoutUnits, apps.pinnedCount)
        val c = layout.slots[loc.second]
        val g = Arrival.scale(progress)
        val dy = PortalSheet.arrivalShift(progress)
        var itemG = 1f
        var itemLift = 0f
        if (g < 0.996f) {
            val baseProgress = ((g - Arrival.GROW_FROM) / (1f - Arrival.GROW_FROM)).coerceIn(0f, 1f)
            val row = layout.slots.count { it.top < c.top - 1f && kotlin.math.abs(it.left - c.left) < 1f }
            val col = layout.slots.count { kotlin.math.abs(it.top - c.top) < 1f && it.left < c.left - 1f }
            val lag = (row * 0.024f + col * 0.008f).coerceAtMost(0.10f)
            val localT = ((baseProgress - lag) / (1f - lag)).coerceIn(0f, 1f)
            itemG = 0.84f + 0.16f * localT
            itemLift = (1f - localT) * 18f
        }
        val ic = PortalSheet.icon(c, if (portalNames) 1f else 0f)
        val cxPanel = c.centerX + (ic.centerX - c.centerX) * itemG
        val cyPanel = c.centerY + dy + itemLift + (ic.centerY - c.centerY) * itemG
        val fx = geometry.fitX
        val fy = geometry.fitY
        val side = minOf(ic.width * itemG * fx, ic.width * itemG * fy)
        val cx = cxPanel * fx
        val cy = cyPanel * fy
        return android.graphics.RectF(cx - side / 2f, cy - side / 2f, cx + side / 2f, cy + side / 2f)
    }

    /** Close the guest on top if it is still the same one the drawer was opened to close. */
    private fun closeGuestIf(task: Int, pkg: String, session: Long) {
        if (session != sheetSession || !sheetUp || !sheetCleanDrawer) return
        var closed = false
        synchronized(placing) {
            val g = guest ?: return
            if (g.task != task || g.pkg != pkg || !g.onTop) return
            if (session != sheetSession || !sheetUp || !sheetCleanDrawer) return
            // The clean drawer stays over the panel after the guest goes: make sure the panel's
            // sleep timer (which runs behind a guest) is re-armed rather than dozing the rear.
            runCatching { events?.onPanelPoke() }
            guestAction("close")
            closed = true
        }
        // Once the guest is closed, release staticArrival, blur, and reveal the resting icon in its slot.
        if (closed) {
            synchronized(sheetLock) {
                if (session == sheetSession && sheetUp && openMorphToken < 0) {
                    sheetCleanDrawer = false
                    sheetStaticDrawer = false
                    shellSheet?.staticArrival(false)
                    shellSheet?.contentBlur(0f)
                    shellSheet?.hiddenApp(-1)
                }
            }
        }
    }

    /** No in-app drawer anymore: slider/button guest is always null. */
    private fun sliderGuest(): String? = null

    /** The thumb's DPI for [pkg] as it stands: its own, else the display's as read, else as its geometry says. */
    private fun thumbOf(pkg: String) =
        portalDpi[pkg] ?: RearDensity.appDefault(pkg) ?: sliderDefault() ?: geometry.dpi

    /**
     * A sideways drag begins: on the settled sheet's slider row it drags the slider's thumb,
     * above it it turns the pages (PortalSheet.swipe), else nothing.
     * The sheet itself stays where it is either way. Under [sheetLock].
     */
    private fun slideStart(x: Float, atMs: Long) {
        setPressed(-1)
        val at = motion.interactiveAt(atMs)
        steady(atMs)
        val layout = sheetLayout()
        slide = if (at == null || !motion.heading || sheetLocked) PortalSheet.Swipe.NONE else PortalSheet.swipe(layout, touchDownY - PortalSheet.arrivalShift(PortalSheet.progress(at)), PortalSheet.scroll(at))
        // The dome has no pages to slide: a sideways drag on the sheet's own strips moves nothing.
        if (portalDome && slide == PortalSheet.Swipe.PAGES) slide = PortalSheet.Swipe.NONE
        when (slide) {
            PortalSheet.Swipe.SLIDER -> {
                val pkg = sliderGuest()
                val track = layout.slider?.track
                if (pkg == null || track == null) { slide = PortalSheet.Swipe.NONE; return }
                sliderPkg = pkg
                sliderFrom = thumbOf(pkg)
                sliderAt = PortalSheet.sliderDrag(track, sliderFrom, x - touchDownX)
                setPressed(PortalSheetPainter.PRESS_THUMB)
                shellSheet?.sliderDrag(sliderAt)
            }
            PortalSheet.Swipe.WIDTH -> {
                val pkg = sliderGuest()
                val track = layout.width?.track
                if (pkg == null || track == null) { slide = PortalSheet.Swipe.NONE; return }
                widthPkg = pkg
                widthFrom = GuestWidth.clamp(geometry, portalWidth[pkg])
                widthAt = PortalSheet.widthDrag(track, geometry, widthFrom, x - touchDownX)
                setPressed(PortalSheetPainter.PRESS_WIDTH_THUMB)
                shellSheet?.widthDrag(widthAt, dragging = true)
            }
            PortalSheet.Swipe.PAGES -> {
                stoppedGlideOnDown = false
                stopAnim()
                pager.grab(x, atMs)
                shellSheet?.page(pager.drag(x, atMs))
            }
            PortalSheet.Swipe.NONE -> Unit
        }
    }

    /** The slide's finger at [x]: the thumb or the pages follow. Under [sheetLock]. */
    private fun slideMove(x: Float, atMs: Long) {
        when (slide) {
            PortalSheet.Swipe.SLIDER -> {
                val track = sheetLayout().slider?.track ?: return
                val dpi = PortalSheet.sliderDrag(track, sliderFrom, x - touchDownX)
                // Drawn only: each DPI change relayouts the whole display, so none is applied mid-drag.
                if (dpi != sliderAt) { sliderAt = dpi; shellSheet?.sliderDrag(dpi) }
            }
            PortalSheet.Swipe.WIDTH -> {
                val track = sheetLayout().width?.track ?: return
                val w = PortalSheet.widthDrag(track, geometry, widthFrom, x - touchDownX)
                if (w != widthAt) { widthAt = w; shellSheet?.widthDrag(w, dragging = true) }
            }
            PortalSheet.Swipe.PAGES -> shellSheet?.page(pager.drag(x, atMs))
            PortalSheet.Swipe.NONE -> Unit
        }
    }

    /** The slide let go at [x]: the slider's value applied, or the pages settling. Under [sheetLock]. */
    private fun slideEnd(x: Float, atMs: Long) {
        when (slide) {
            PortalSheet.Swipe.SLIDER -> {
                slideMove(x, atMs)
                setPressed(-1)
                val pkg = sliderPkg
                // Still the guest it was dragged for, and the thumb moved from where the drag
                // took it up: applied, once, now. Measured from there, not from the value as
                // it stands — a display default read mid-drag, or one off the slider's steps,
                // must not apply a value nobody chose.
                if (pkg != null && pkg == sliderGuest() && sliderAt != RearDensity.clamp(sliderFrom)) setAppDpi(pkg, sliderAt)
                shellSheet?.sliderDrag(null)
                sliderPkg = null
            }
            PortalSheet.Swipe.WIDTH -> {
                slideMove(x, atMs)
                setPressed(-1)
                val pkg = widthPkg
                if (pkg != null && pkg == sliderGuest() && widthAt != widthFrom) setAppWidth(pkg, widthAt)
                shellSheet?.widthDrag(widthAt, dragging = false)
                widthPkg = null
            }
            PortalSheet.Swipe.PAGES -> {
                pager.release(x, atMs)
                startAnim()
            }
            PortalSheet.Swipe.NONE -> Unit
        }
        slide = PortalSheet.Swipe.NONE
    }

    /** Settles it shut, then [then] on a thread of its own. Under [sheetLock]. */
    private fun shutSheet(atMs: Long, then: (() -> Unit)?) {
        stopFaceCheck(showPad = false)
        motion.settle(0f, atMs)
        afterShut = then
        afterMotion(atMs)
    }

    /**
     * A button's choice, run once the sheet is down, on a thread of its own. [index] 0 is
     * Panel when the guest was on top ([guestOnTop], as the sheet showed it), else Resume;
     * 1 Front; 2 Close. Each is a [PortalAction.Step] (spec "Settled on the device" 1):
     *
     * - Panel, front locked (`keyguardShowing()`): `am display move-stack <guest> 0`. The
     *   guest goes behind the keyguard, unseen and not relaunched (35 ms measured), which
     *   leaves our panel on top of the rear; the rear is woken. HyperOS refuses `am start` of
     *   the panel while the front is locked, so this is the only way. The guest is then
     *   [Guest.hiddenOnFront]: still the guest, behind (see [GuestGate]).
     * - Panel, front unlocked: `am start --display <rear>` of the panel, over the guest.
     * - Resume of a hidden guest: `move-stack <guest> <rear>` and a wake ([unhide]).
     * - Resume of a guest behind the panel on the rear: the panel moves its own task to the
     *   back (RearActivity.ACTION_PORTAL_STEP_BACK, passed on by the app), locked or not. Only if the
     *   panel is still what the rear shows on top after [STEP_BACK_LIMIT_MS] (looked at
     *   every [STEP_BACK_POLL_MS]; nothing read is trusted as done): `move-stack <guest> 0` and
     *   back to the rear (a move to the display a task is already on does not raise it) —
     *   seen on the front for a moment when it is unlocked.
     *
     * Which of Panel / Resume runs is decided from the guest as it is when the button runs,
     * not as the sheet showed it — and when the guest is already where the button would
     * have put it, neither does; a refused `am start` of the panel changes nothing.
     * - Front: `move-stack <guest> 0`, Close: its task removed as Recents does — either way the guest ends and
     *   the panel comes back ([guestAction]).
     * - On a private display: Panel and Resume only hide and show our layers (HIDE_LAYERS,
     *   SHOW_LAYERS), the app alive on its display; Front and Close are the same, and its display
     *   goes when the guest ends — after the move, so that it is not destroyed with it.
     *
     * The guest's DPI stays through Panel and Resume (kept while the guest lives); the frame
     * follows whether it is on top.
     */
    private fun onSheetButton(index: Int, guestOnTop: Boolean) {
        // Decided from the guest as it is now, not as the sheet showed it when it opened.
        val step = synchronized(placing) {
            val g = guest ?: return
            // Panel (shown over a guest on top) or Resume (shown over one behind), and the
            // guest has since gone where the button would have put it: nothing left to do.
            // Running the other one instead would undo what was asked for.
            if (index == 0 && g.onTop != guestOnTop) {
                Log.i(TAG, "portal sheet: ${if (guestOnTop) "Panel" else "Resume"} — the guest is ${if (g.onTop) "on top" else "behind"} already; nothing to do")
                return
            }
            PortalAction.strip(index, g.onTop, g.hiddenOnFront, g.onPrivate) { keyguardShowing() }
        } ?: return
        Log.i(TAG, "portal sheet: $step")
        when (step) {
            // Each change of what is on top of the rear but Close happens under a cover of
            // the rear as it was, slid away once the new top has drawn (covered). Close keeps
            // the system's own close animation, which already plays for it.
            PortalAction.Step.HIDE_ON_FRONT -> synchronized(placing) {
                val g = guest ?: return
                covered("the panel", { panelShown(g) }) {
                    // Refused, it is still on top, and the keep-alive goes on seeing it there.
                    if (!moveToDisplay(g.task, 0)) return@covered false
                    guest = g.copy(onTop = false, hiddenOnFront = true)
                    guestBehind(g.pkg)
                    wake(rearDisplay())
                    true
                }
            }
            PortalAction.Step.START_PANEL -> synchronized(placing) {
                val g = guest ?: return
                covered("the panel", { panelShown(g) }) {
                    // Refused (the front locked in between, say): the guest is still on top, and
                    // its state and frame stay as they are.
                    if (!startPanel("Panel")) return@covered false
                    markOnTop(g.task, false)
                    guestBehind(g.pkg)
                    true
                }
            }
            // Nothing moves: the panel is under the layers, and comes out from under them.
            PortalAction.Step.HIDE_LAYERS -> synchronized(placing) {
                val g = guest ?: return
                covered("the panel", { panelShown(g) }, { awaitPanelLive(g) }) {
                    markOnTop(g.task, false)
                    guestBehind(g.pkg)
                    true
                }
            }
            PortalAction.Step.SHOW_LAYERS -> synchronized(placing) {
                val g = guest ?: return
                val area = privateDisplay?.rotation?.displayBounds ?: privateArea()
                val back = covered(g.pkg, { drawnOn(g.pkg, g.task, g.privateDisplay, area) }, { stripFor() }) {
                    // Back at its root may have put its task behind on its display: started again.
                    if (GuestTask.byId(exec("am stack list"), g.task)?.visible == false) {
                        launcherOf(g.pkg)?.let { exec("am start --display ${g.privateDisplay} -n ${shellQuote(it)}") }
                    }
                    privateDisplay?.ensureAwake()
                    guestOnTopAgain(g, "Resume", showFrame = false)
                    true
                }
                if (back) {
                    if (guest?.let { it.task == g.task && it.onTop } == true) chromeShow()
                    wake(rearDisplay())
                }
            }
            PortalAction.Step.UNHIDE -> synchronized(placing) {
                val g = guest ?: return
                // The frame after the reveal, not before the guest is seen.
                val back = covered(g.pkg, { drawnOn(g.pkg, g.task, rearDisplay()) }, { stripFor() }) {
                    unhide("Resume", showFrame = false)
                }
                if (back) {
                    if (guest?.let { it.task == g.task && it.onTop } == true) chromeShow()
                    wake(rearDisplay())
                }
            }
            PortalAction.Step.PANEL_STEPS_BACK -> synchronized(placing) {
                val g = guest ?: return
                val back = covered(g.pkg, { drawnOn(g.pkg, g.task, rearDisplay()) }, { stripFor() }) changed@{
                    // The panel moves its own task to the back (RearActivity.ACTION_PORTAL_STEP_BACK):
                    // the guest is on top without leaving the rear, locked or not.
                    // Through the app (IRearEvents): the panel's receiver takes only the app.
                    if (events?.let { runCatching { it.onPanelStepBack() }.isSuccess } != true)
                        Log.w(TAG, "portal: no app to pass the step back on — the guest stays behind the panel")
                    // Watched until the guest is on top, up to STEP_BACK_LIMIT_MS: the broadcast
                    // reaches the panel when it does, and one look after a fixed wait took a slow
                    // step back for none.
                    val until = android.os.SystemClock.elapsedRealtime() + STEP_BACK_LIMIT_MS
                    var top: String?
                    do {
                        try { Thread.sleep(STEP_BACK_POLL_MS) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); return@changed false }
                        top = rearTop(g)
                    } while (top != g.pkg && android.os.SystemClock.elapsedRealtime() < until)
                    val now = guest?.takeIf { it.task == g.task } ?: return@changed false
                    // A guard come up meanwhile is why the panel stayed (RearActivity refuses the
                    // step back then); the fallback would take the guest past it.
                    if (top == PKG && panelGuarded) {
                        Log.i(TAG, "portal: the panel is guarded — ${g.pkg} stays behind it")
                        return@changed false
                    }
                    // Only the panel itself still on top is a step back that did not happen. Nothing
                    // read (a dark rear composes nothing) or something else is no proof against
                    // it, and the fallback is seen on the front.
                    if (top == PKG) {
                        // The fallback: out to display 0 and back, since a move to the display a
                        // task is already on does not raise it. Seen on the front for a moment
                        // when it is unlocked.
                        Log.i(TAG, "portal: the panel did not step back — ${g.pkg} through the front")
                        moveToDisplay(g.task, 0)
                        if (!moveToDisplay(g.task, rearDisplay())) return@changed false
                        shapeGuest(g.task, g.pkg, "back from the front")
                    } else if (top != g.pkg) {
                        Log.i(TAG, "portal: after the step back the rear's top is ${top ?: "unknown"} — trusting it")
                    }
                    // The frame after the reveal, not before the guest is seen.
                    guestOnTopAgain(now, "Resume", showFrame = false)
                    true
                }
                if (back) {
                    if (guest?.let { it.task == g.task && it.onTop } == true) chromeShow()
                    wake(rearDisplay())
                }
            }
            // Moving a task between displays plays no animation: the guest used to vanish from
            // the rear at once. Covered, and the panel revealed as Panel reveals it.
            PortalAction.Step.FRONT -> synchronized(placing) {
                val g = guest ?: return
                covered("the panel", { panelShown(g) }, { awaitPanelLive(g) }) {
                    guestAction("front")
                    guest == null
                }
            }
            PortalAction.Step.CLOSE -> guestAction("close")
        }
    }

    /** The guest no longer on top: no frame, and the sheet told. Its DPI stays. Under [placing]. */
    private fun guestBehind(pkg: String) {
        chromeHide()
        syncDensity("$pkg is behind")
        syncSheetGuest()
    }

    /**
     * [g] on top of the rear again, not hidden: frame, density, touches, the sheet's buttons.
     * The frame not yet with [showFrame] false: a covered Resume shows it after its reveal.
     * Under [placing].
     */
    private fun guestOnTopAgain(g: Guest, why: String, showFrame: Boolean = true) {
        Log.i(TAG, "portal: ${g.pkg} on top again — $why")
        guest = g.copy(onTop = true, hiddenOnFront = false)
        syncDensity("${g.pkg} is on top")
        if (showFrame) chromeShow()
        syncTouchWatch()
        syncSheetGuest()
    }

    /**
     * A guest Panel hid on display 0 moved back onto the rear, on top. False when there is
     * no hidden guest or the move was refused. Under [placing].
     */
    private fun unhide(why: String, showFrame: Boolean = true): Boolean {
        val g = guest?.takeIf { it.hiddenOnFront } ?: return false
        if (!moveToDisplay(g.task, rearDisplay())) return false
        shapeGuest(g.task, g.pkg, "back from the front")
        guestOnTopAgain(g, "back from the front: $why", showFrame)
        return true
    }

    /**
     * Our panel started over whatever is on the rear, with the last payload as show() starts
     * it; false (logged) when `am start` says it was refused, or no panel task is there after
     * it — HyperOS aborts a start under the keyguard without a word (see [show]). Under [placing].
     */
    private fun startPanel(why: String): Boolean {
        val out = exec("am start --display ${rearDisplay()} -n $PKG/$ACTIVITY --es state ${shellQuote(lastPayload)}")
        if (out.contains("Error", ignoreCase = true) || out.contains("Exception", ignoreCase = true)) {
            Log.w(TAG, "portal: $why — the panel's start was refused: ${out.take(200)}")
            return false
        }
        if (pollTaskId() <= 0) {
            Log.w(TAG, "portal: $why — no panel task after its start; taken as refused")
            return false
        }
        // An existing panel task's launch intent is not trusted for state; deliver it on the
        // app's own receiver channel as well.
        context?.sendBroadcast(
            android.content.Intent(RearActivity.ACTION_STATE).setPackage(PKG)
                .putExtra(RearActivity.EXTRA_STATE, lastPayload),
        )
        return true
    }

    /**
     * The package the rear composes on top (SurfaceFlinger, as the keep-alive reads it), with
     * a window of [g]'s task read as [g]'s own package; null when nothing is read.
     */
    private fun rearTop(g: Guest): String? {
        val entry = GuestTask.byId(exec("am stack list"), g.task)
        val taskTop = entry?.top?.substringBefore('/')?.takeIf { it.isNotEmpty() }
        val rear = rearPhysicalId()
        return SurfaceDump.topPackage(
            exec("dumpsys SurfaceFlinger"),
            isRear = { id -> if (rear != null) id == rear else id.endsWith(REAR_PHYSICAL_ID_SUFFIX) },
            known = listOfNotNull(g.pkg, PKG, taskTop),
        ).let { if (it != null && it == taskTop) g.pkg else it }
    }

    /**
     * The front unlocked with a guest hidden on it: the guest is showing there now. It goes
     * back to the rear, and — since Panel is what put it on the front — behind the panel:
     * moved to the rear, then the panel started over it, finishing as Panel does unlocked
     * (START_PANEL). The rear is left as it is (lit or not). The user unlocked the front, so
     * the guest no longer has a keyguard to hide behind; ending it instead would lose the
     * app's place. KNOWN, AND INHERENT: between the unlock and USER_PRESENT reaching us
     * (or the next keep-alive tick) the guest is seen on the front, and for the moment
     * between its move and the panel's start it is on top of the rear.
     * From the keep-alive (GUEST_EXPOSED) and from [ensureOnRear], which the app process runs
     * on USER_PRESENT, so it is back within a moment of the unlock. Under [placing].
     */
    private fun unhideIfExposed(why: String) {
        if (guest?.hiddenOnFront != true || keyguardShowing()) return
        val g = guest ?: return
        // Already back on the rear (somebody moved it): only the flag was stale.
        if (GuestTask.byId(exec("am stack list"), g.task)?.display != 0) {
            guestRef.compareAndSet(g, g.copy(hiddenOnFront = false))
            return
        }
        if (!moveToDisplay(g.task, rearDisplay())) return
        shapeGuest(g.task, g.pkg, "back from the front")
        if (!startPanel("back from the front: $why")) {
            // The panel refused: the guest is on top of the rear, and is shown as such.
            guestOnTopAgain(g, "back from the front: $why")
            return
        }
        Log.i(TAG, "portal: ${g.pkg} back from the front ($why), behind the panel")
        guest = g.copy(onTop = false, hiddenOnFront = false)
        guestBehind(g.pkg)
    }

    // -- DPI from the back ----------------------------------------------------------------
    //
    // While there is a guest, the open sheet scrolls on to its DPI slider (PortalSheet.layout):
    // dragged, it only shows the value; let go, tapped on its track, or its value tapped
    // (Default), the value is applied at once — the guest relayouts — and saved: the config
    // is the app process's to write, so the value goes there through IRearEvents once
    // changes pause ([DpiEdits]), and comes back with the next payload.

    /** Guards [dpiEdits] and the writes to [portalDpi]. A leaf, taken under [sheetLock] or alone. */
    private val dpiLock = Any()
    private val dpiEdits = DpiEdits()
    /** The app process's ear (setEvents); null until it registers, or after it died. */
    @Volatile private var events: IRearEvents? = null
    @Volatile private var eventsUid = -1

    override fun setEvents(events: IRearEvents?) {
        synchronized(sheetLock) {
            stopFaceCheck()
            rearFaceEnabled = false
            eventsUid = android.os.Binder.getCallingUid()
            this.events = events
        }
        // Changes made while nobody listened go now.
        if (events != null) {
            scheduleDpiFlush()
            scheduleWidthFlush()
            flushRotation()
            syncBackLock(force = true)
            flushConfined()
            flushPortalPins()
            if (panelCovered) tellPanelCovered()
        }
    }

    /** Pins changed on the back's quick-app sidebar, waiting for the app process to hear of them. */
    private val pendingPortalPins = LinkedHashMap<String, Boolean>()

    private fun pinPortalApp(pkg: String, pinned: Boolean) {
        synchronized(pinLock) { pendingPortalPins[pkg] = pinned }
        flushPortalPins()
    }

    private fun flushPortalPins() {
        val due = synchronized(pinLock) {
            if (events == null || pendingPortalPins.isEmpty()) return
            pendingPortalPins.map { it.key to it.value }.also { pendingPortalPins.clear() }
        }
        val ev = events ?: return
        for ((pkg, pinned) in due) {
            runCatching { ev.onPortalPinned(pkg, pinned) }.onFailure { e ->
                Log.w(TAG, "portal: pin for $pkg not handed on: ${e.message}")
                synchronized(pinLock) { if (pkg !in pendingPortalPins) pendingPortalPins[pkg] = pinned }
            }
        }
    }

    private val pinLock = Any()

    /** [portalDpi] set to what [make] returns (under [dpiLock]), and the sheet told. Any thread. */
    private fun setPortalDpi(make: () -> Map<String, Int>) {
        synchronized(dpiLock) {
            portalDpi = make()
            shellSheet?.dpiValues(RearDensity.withDefaults(portalDpi))
        }
    }

    /** [pkg]'s DPI set to [dpi] (null: Default) from the back. Under [sheetLock], on the reader thread: nothing here waits. */
    private fun setAppDpi(pkg: String, dpi: Int?) {
        setPortalDpi {
            dpiEdits.put(pkg, dpi, android.os.SystemClock.uptimeMillis())
            if (dpi == null) portalDpi - pkg else portalDpi + (pkg to dpi)
        }
        Log.i(TAG, "portal sheet: $pkg's DPI ${dpi ?: "back to default"} from the back")
        // Live if it is the guest. `wm density` takes a moment: off this thread, one at a
        // time; each run reads the latest map, so a quick run of changes ends at the last one.
        if (guest?.pkg == pkg) runCatching { densityWorker.execute { syncDensity("$pkg set on the back") } }
        scheduleDpiFlush()
        // Apps that read their size at start only take it fresh: restarted once the sheet is down.
        if (guest?.pkg == pkg) restartAfterSheet = pkg
    }

    /** [portalWidth] set to what [make] returns (under [dpiLock]), and the sheet told. Any thread. */
    private fun setPortalWidth(make: () -> Map<String, Int>) {
        synchronized(dpiLock) {
            portalWidth = make()
            shellSheet?.widthValues(portalWidth)
        }
    }

    /**
     * [pkg]'s width set to [w] (null: the whole) from the back. Saved through the app as a DPI is;
     * the app moves into it when the sheet is down ([sheetDown]), not under it. A width is a place
     * right of the cameras, so an app not kept there is from now on. Under [sheetLock], on the reader.
     */
    private fun setAppWidth(pkg: String, w: Int?) {
        setPortalWidth {
            widthEdits.put(pkg, w, android.os.SystemClock.uptimeMillis())
            if (w == null) portalWidth - pkg else portalWidth + (pkg to w)
        }
        Log.i(TAG, "portal sheet: $pkg ${w?.let { "$it px wide" } ?: "the whole width"} from the back")
        if (w != null && guest?.takeIf { it.pkg == pkg }?.let { keepsRight(it) } == false) {
            setAppConfined(pkg, true)
            shellSheet?.keepRight(true)
        }
        scheduleWidthFlush()
        // Restarted in it when the sheet is down: not under the sheet, whose picture the cover would be.
        if (guest?.pkg == pkg) restartAfterSheet = pkg
    }

    /** The width's box shown a moment for a tap, as a drag shows it. */
    private fun flashWidth(w: Int?) {
        val s = shellSheet ?: return
        s.widthDrag(w, dragging = true)
        runCatching { sheetClock.schedule({ s.widthDrag(null, dragging = false) }, WIDTH_FLASH_MS, java.util.concurrent.TimeUnit.MILLISECONDS) }
    }

    /** Guarded by [dpiLock], as [dpiEdits]: the widths set on the back until a payload carries them. */
    private val widthEdits = DpiEdits()
    private val rotationEdits = DpiEdits(delayMs = 0)

    private fun setAppRotation(pkg: String, turns: Int) {
        synchronized(dpiLock) {
            rotationEdits.put(pkg, turns.takeUnless { it == 0 }, android.os.SystemClock.uptimeMillis())
            portalRotation = if (turns == 0) portalRotation - pkg else portalRotation + (pkg to turns)
            shellSheet?.rotationValues(portalRotation)
        }
        flushRotation()
        if (guest?.pkg == pkg) restartAfterSheet = pkg
    }

    private fun flushRotation() {
        val ev = events ?: return
        val due = synchronized(dpiLock) { rotationEdits.due(android.os.SystemClock.uptimeMillis()) }
        for ((pkg, turns) in due) {
            runCatching { ev.onPortalRotation(pkg, turns ?: 0) }.onFailure {
                synchronized(dpiLock) { rotationEdits.unsend(pkg, turns) }
                Log.w(TAG, "portal: rotation for $pkg not saved: ${it.message}")
            }
        }
    }

    /** [flushWidth] when the next width falls due. Any thread. */
    private fun scheduleWidthFlush() {
        val at = synchronized(dpiLock) { widthEdits.nextDueAt() } ?: return
        val wait = (at - android.os.SystemClock.uptimeMillis()).coerceAtLeast(0L)
        runCatching { sheetClock.schedule({ flushWidth() }, wait, java.util.concurrent.TimeUnit.MILLISECONDS) }
    }

    /** The widths that have fallen due handed to the app process, as [flushDpi] does the DPIs. */
    private fun flushWidth(all: Boolean = false) {
        if (events == null) return
        val due = synchronized(dpiLock) { widthEdits.due(if (all) Long.MAX_VALUE else android.os.SystemClock.uptimeMillis()) }
        for ((pkg, w) in due) {
            val ev = events
            if (ev == null) { synchronized(dpiLock) { widthEdits.unsend(pkg, w) }; continue }
            runCatching { ev.onPortalWidth(pkg, w ?: 0) }.onFailure {
                Log.w(TAG, "portal: width for $pkg not handed on: ${it.message}")
                if (it is android.os.DeadObjectException) {
                    synchronized(dpiLock) { widthEdits.unsend(pkg, w) }
                    if (events === ev) events = null
                }
            }
        }
        if (!all) scheduleWidthFlush()
    }

    /** [pkg]'s "Keep right of the cameras" set from the back. Under [sheetLock], on the reader: nothing here waits. */
    private fun setAppConfined(pkg: String, on: Boolean) {
        synchronized(dpiLock) {
            confinedEdits.put(pkg, on, android.os.SystemClock.uptimeMillis())
            portalConfined = if (on) portalConfined + pkg else portalConfined - pkg
        }
        if (on) wholeAnyway.remove(pkg) else wantedWhole(pkg)
        Log.i(TAG, "portal sheet: $pkg ${if (on) "kept right of the cameras" else "on the whole rear"}, from the back")
        syncSheetKeepRight()
        flushConfined()
    }

    /**
     * The switches made on the back handed to the app, off the caller's thread. With nobody
     * listening they wait for [setEvents]; one the listener died under is due again, as a DPI's.
     */
    private fun flushConfined() {
        runCatching {
            pokeWorker.execute {
                val ev = events ?: return@execute
                val due = synchronized(dpiLock) { confinedEdits.due(android.os.SystemClock.uptimeMillis()) }
                for ((pkg, on) in due) runCatching { ev.onPortalConfined(pkg, on) }.onFailure {
                    Log.w(TAG, "portal: camera setting for $pkg not handed on: ${it.message}")
                    if (it is android.os.DeadObjectException) {
                        if (events === ev) events = null
                        synchronized(dpiLock) { confinedEdits.unsend(pkg, on) }
                    }
                }
            }
        }
    }

    private val densityWorker by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { r -> guardedThread("portal-density", r) }
    }

    /** A [flushDpi] when the next edit falls due. Any thread. */
    private fun scheduleDpiFlush() {
        val at = synchronized(dpiLock) { dpiEdits.nextDueAt() } ?: return
        val wait = (at - android.os.SystemClock.uptimeMillis()).coerceAtLeast(0L)
        runCatching { sheetClock.schedule({ flushDpi() }, wait, java.util.concurrent.TimeUnit.MILLISECONDS) }
    }

    /**
     * The edits that have fallen due ([all]: every one, as the service goes) handed to the
     * app process. With nobody listening they wait — [setEvents] sends them — and on the
     * way out they are lost: the overlay then lets the config win after its hold. One the
     * listener died under (or was dropped before) is due again ([DpiEdits.unsend]), for the
     * next [setEvents].
     */
    private fun flushDpi(all: Boolean = false) {
        if (events == null) return
        val due = synchronized(dpiLock) { dpiEdits.due(if (all) Long.MAX_VALUE else android.os.SystemClock.uptimeMillis()) }
        for ((pkg, dpi) in due) {
            val ev = events
            if (ev == null) { synchronized(dpiLock) { dpiEdits.unsend(pkg, dpi) }; continue }
            runCatching { ev.onPortalDpi(pkg, dpi ?: 0) }.onFailure {
                val dead = it is android.os.DeadObjectException
                Log.w(TAG, "portal: DPI for $pkg not handed on: ${it.message}" + if (dead) " — kept for the next listener" else "")
                // Only a dead listener: it is dropped, so this cannot spin; anything else
                // would be re-sent at once, and fail the same way.
                if (dead) {
                    synchronized(dpiLock) { dpiEdits.unsend(pkg, dpi) }
                    if (events === ev) events = null
                }
            }
        }
        if (!all) scheduleDpiFlush()
    }

    // -- the back's lock ----------------------------------------------------------------------
    //
    // See BackLock. While the phone is locked the portal sheet is a keypad for the phone's own code
    // (LockCheck asks the system); the right one opens it until the back goes dark or the phone
    // locks again. A guest up when the back locks goes behind the panel, and Resume wants the code.

    /** Guards [rearLock]. A leaf. */
    private val lockGuard = Any()
    private val rearLock = BackLock()
    /** The phone's lock type, read off `dumpsys lock_settings` ([refreshLockKind]); null until read. */
    @Volatile private var lockKind: BackLock.Kind? = null
    /** The open sheet is the lock. Under [sheetLock], read anywhere. */
    @Volatile private var sheetLocked = false
    /** Until when (uptime) the lock is leaving, its code given: taps on the sheet wait for it. */
    @Volatile private var unlockingUntil = 0L
    /** The code being typed, its message, and whether one is being checked. Under [sheetLock]. */
    private val lockEntry = BackLock.Entry()
    private var lockMessage: String? = null
    private var lockWrong = false
    private var lockChecking = false
    @Volatile private var sheetSession = 0L
    private var checkSession = 0L

    private fun invalidateCodeCheck() {
        checkSession++
        lockChecking = false
        clearLockInput()
    }

    /** A password's keyboard page, and a pattern being drawn: its dots, the finger, whether one is down. Under [sheetLock]. */
    private var kbPage = PortalSheet.KB_LOWER
    private var patternCells: List<Int> = emptyList()
    private var patternFinger: Pair<Float, Float>? = null
    private var patternActive = false
    private var pinKeyDown = -1
    private var pinKeyDownX = 0f
    private var pinKeyDownY = 0f
    private var pinKeyCancelled = false
    private var lockCloseDown = false
    private var lockCloseDownX = 0f
    private var lockCloseDownY = 0f
    private var lockCloseCancelled = false

    /**
     * DEBUG BUILDS ONLY: a lock to try without the phone's own (`setprop debug.newrearui.lockdemo
     * pin|pattern|password`, "" to end). The sheet is the lock every time it opens, whatever the
     * phone, and checks against made-up codes, never the system: PIN 1234, a Z pattern (1235789),
     * the password "magic". For seeing each lock right and wrong.
     */
    private fun lockDemo(): BackLock.Kind? {
        if (!BuildConfig.DEBUG) return null
        val v = runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.newrearui.lockdemo") as? String
        }.getOrNull()?.trim()?.lowercase()
        return when (v) { "pin" -> BackLock.Kind.PIN; "pattern" -> BackLock.Kind.PATTERN; "password" -> BackLock.Kind.PASSWORD; else -> null }
    }

    private fun demoCode(kind: BackLock.Kind) = when (kind) {
        BackLock.Kind.PATTERN -> "1235789"
        BackLock.Kind.PASSWORD -> "magic"
        else -> "1234"
    }

    /** What takes the code on the sheet: the demo's, else the phone's lock (a PIN until read). */
    private fun lockMode(): BackLock.Kind = lockDemo() ?: lockKind?.takeIf { it != BackLock.Kind.NONE } ?: BackLock.Kind.PIN

    private val lockWorker by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { r -> guardedThread("back-lock", r) }
    }

    /**
     * The front watched for the back's lock: the front going dark, or the phone unlocked and locked
     * again, locks the back. Read here because the sheet and the keep-alive looked too seldom: a lock,
     * an unlock on the front and a lock again between two looks left the back open (the owner,
     * 2026-11-08). Two binder reads every [FRONT_WATCH_MS]; a daemon, gone with the process.
     */
    private fun watchFrontLock() {
        refreshLockKind()
        frontLockWatchThread = Thread({
            var frontWasOn: Boolean? = null
            // Whether the phone was locked when the front was last seen lit.
            var lockedWhileOn: Boolean? = null
            try {
                while (!Thread.currentThread().isInterrupted) {
                    runCatching {
                        val on = context?.getSystemService(android.hardware.display.DisplayManager::class.java)
                            ?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.state == android.view.Display.STATE_ON
                        val locked = phoneLocked()
                        synchronized(lockGuard) {
                            if (!on && frontWasOn == true && lockedWhileOn != true) rearLock.dark()
                            rearLock.seen(locked)
                        }
                        if (on) lockedWhileOn = locked
                        frontWasOn = on
                        syncBackLock()
                        val backNowLocked = backLockedNow
                        if (sheetLocked && sheetUp && !backNowLocked) openedElsewhere()
                        if (backNowLocked) {
                            if (sheetUp && !sheetLocked) relockSheet()
                            guest?.takeIf { it.onTop && it.onPrivate && !lockVeiled }?.let { veil(it) }
                        }
                        if (lockVeiled) {
                            if (!backLocked()) {
                                // The successful rear check owns the reveal until its checkmark
                                // finishes. The watcher must not expose the guest mid-animation.
                                if (!sheetUp || android.os.SystemClock.uptimeMillis() >= unlockingUntil) {
                                    unveil("the phone is unlocked")
                                }
                            }
                            else if (rearLit(rearDisplay()) != true || panelGuarded) coverShown = false
                            else if (!coverShown && !sheetUp && !dozing) { coverShown = openLockCover() }
                        }
                    }
                    Thread.sleep(FRONT_WATCH_MS)
                }
            } catch (_: InterruptedException) {
            }
        }, "front-lock-watch").apply { isDaemon = true; start() }
    }

    /** Whether the phone is locked: its keyguard's word, or the lock screen showing where that cannot be had. */
    private fun phoneLocked(): Boolean = runCatching {
        context?.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceLocked
    }.getOrNull() ?: keyguardShowing()

    /**
     * The back's lock as last looked at ([syncBackLock]): what draws reads, every frame, with no
     * binder call. Locked until first looked at.
     */
    @Volatile private var backLockedNow = true
    /** Notifications keep their words while locked (PanelConfig.lockedNoticeText). */
    @Volatile private var lockedNoticeText = false
    /** Top-edge pull sides swapped (PanelConfig.swapTopPulls). */
    @Volatile private var swapTopPulls = false

    /** [backLockedNow] looked at again, and the panel told when it changed (IRearEvents.onBackLock). Any thread. */
    private fun syncBackLock(force: Boolean = false) {
        val now = backLocked()
        if (now == backLockedNow && !force) return
        backLockedNow = now
        Log.i(TAG, "back lock: ${if (now) "on" else "off"}")
        runCatching { events?.onBackLock(now) }
        // What is up over the back shows it at once, not at its next frame.
        runCatching { notices.lockChanged() }
        runCatching { controlCenter.lockChanged() }
    }

    /** Whether the back is locked now (BackLock). Any thread; one binder call. */
    // The user can set a device credential while this long-lived service still
    // remembers NONE. Do not expose a guest while waiting for the async type read.
    private fun effectiveLockKind(phone: Boolean): BackLock.Kind? {
        val cached = lockKind
        if (phone && cached == BackLock.Kind.NONE) {
            val secure = runCatching {
                context?.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceSecure
            }.getOrNull()
            return cached.takeIf { secure == false }
        }
        return cached
    }

    private fun requiresBackUnlock(phone: Boolean): Boolean =
        synchronized(lockGuard) { rearLock.locked(effectiveLockKind(phone), phone) }

    private fun backLocked(): Boolean = lockDemo() != null || requiresBackUnlock(phoneLocked())

    /** [backLocked], said in the log with why: for a sheet opening, not for every look. */
    private fun backLockedSaid(): Boolean {
        val demo = lockDemo()
        val phone = phoneLocked()
        val locked = demo != null || requiresBackUnlock(phone)
        Log.i(TAG, "back lock: ${if (locked) "locked" else "open"} — phone ${if (phone) "locked" else "unlocked"}, " +
            "lock ${lockKind ?: "unread"}, given here ${synchronized(lockGuard) { rearLock.unlockedHere }}" + (demo?.let { ", demo $it" } ?: ""))
        return locked
    }

    /** The lock type read again, off the caller's thread. */
    private fun refreshLockKind() {
        runCatching {
            lockWorker.execute {
                BackLock.kindOf(exec("dumpsys lock_settings"))?.let { k ->
                    if (k != lockKind) {
                        lockKind = k
                        Log.i(TAG, "back lock: the phone's lock is ${k.name}")
                        synchronized(sheetLock) {
                            if (sheetUp && sheetLocked && !lockChecking) {
                                clearLockInput()
                                pushLock()
                            }
                        }
                    }
                }
            }
        }
    }

    /** The keypad as the sheet lays it out. */
    private fun keypadNow() = PortalSheet.keypad(shellSheet?.lensRight ?: geometry.cutoutUnits, geometry.fitY / geometry.fitX)

    /** The pattern's dots as the sheet lays them out, round on this rear. */
    private fun patternNow() = PortalSheet.patternGrid(shellSheet?.lensRight ?: geometry.cutoutUnits, geometry.fitY / geometry.fitX)

    /** The lock drawn as it stands. Under [sheetLock]. */
    private fun pushLock(s: ShellSheet? = shellSheet) {
        val kind = lockMode()
        // Shooting for the site (ShootMode): the demo lock as the real one reads.
        val demo = if (lockDemo() != null && !ShootMode.capturesShown()) " (demo)" else ""
        s?.lock(
            PortalSheetPainter.LockLook(
                title = when (kind) {
                    BackLock.Kind.PATTERN -> "Draw pattern$demo"
                    BackLock.Kind.PASSWORD -> "Enter password$demo"
                    else -> "Enter PIN$demo"
                },
                entered = lockEntry.length, message = lockMessage, wrong = lockWrong, pressedKey = -1,
                facePrompt = faceHint,
                kind = kind, pattern = patternCells, finger = patternFinger, page = kbPage,
            ),
        )
    }

    /** The word for a wrong code of the lock's kind. */
    private fun wrongWord() = when (lockMode()) {
        BackLock.Kind.PATTERN -> "Wrong pattern"
        BackLock.Kind.PASSWORD -> "Wrong password"
        else -> "Wrong PIN"
    }

    /** The sheet's lock state back to nothing typed. Under [sheetLock]. */
    private fun clearLockInput() {
        lockEntry.clear()
        lockMessage = null
        lockWrong = false
        kbPage = PortalSheet.KB_LOWER
        patternCells = emptyList()
        patternFinger = null
        patternActive = false
        pinKeyDown = -1
        pinKeyCancelled = false
        lockCloseDown = false
        lockCloseCancelled = false
    }

    /** Instant tap on the middle-left circular X button to close any lock pad (PIN / Pattern / Password). */
    private fun lockCloseTouch(e: RearTouches.Event): Boolean {
        val tracking = lockCloseDown
        if (!sheetUp || !sheetLocked || lockChecking) {
            lockCloseDown = false
            lockCloseCancelled = false
            return false
        }
        val ready = motion.settled(e.atMs) != null ||
            motion.interactiveAt(e.atMs)?.let { PortalSheet.progress(it) >= 0.85f && motion.heading } == true
        if (!tracking && (e !is RearTouches.Down || !ready)) return false
        when (e) {
            is RearTouches.Down -> {
                if (!PortalSheet.isLockCloseHit(keypadNow(), e.x, e.y)) return false
                lockCloseDown = true
                lockCloseDownX = e.x
                lockCloseDownY = e.y
                lockCloseCancelled = false
                setPressed(PortalSheetPainter.PRESS_LOCK_CLOSE)
                pokePanel()
            }
            is RearTouches.Move -> {
                if (maxOf(kotlin.math.abs(e.x - lockCloseDownX), kotlin.math.abs(e.y - lockCloseDownY)) > EdgeGestures.SLOP * 2) {
                    lockCloseCancelled = true
                    setPressed(-1)
                }
            }
            is RearTouches.Up -> {
                val cancelled = lockCloseCancelled
                lockCloseDown = false
                lockCloseCancelled = false
                setPressed(-1)
                if (!cancelled) shutSheet(e.atMs, null)
            }
        }
        return true
    }

    /**
     * A finger on a pattern lock, taken from the raw touches before the sheet's gestures see them:
     * a drag there draws the pattern, not the sheet. True when it was the pattern's. Under [sheetLock].
     */
    private fun patternTouch(e: RearTouches.Event): Boolean {
        val drawing = patternActive
        if (!sheetUp || !sheetLocked || lockChecking || lockMode() != BackLock.Kind.PATTERN) { patternActive = false; return false }
        if (!drawing && (e !is RearTouches.Down || motion.settled(e.atMs) == null)) return false
        val grid = patternNow()
        val cell = PortalSheet.cellAt(grid, e.x, e.y)
        when (e) {
            is RearTouches.Down -> {
                if (cell < 0) return false
                patternActive = true
                patternCells = listOf(cell)
                patternFinger = e.x to e.y
                lockMessage = null
                lockWrong = false
                pokePanel()
            }
            is RearTouches.Move -> {
                if (cell >= 0) {
                    val next = PortalSheet.patternAdd(patternCells, cell)
                    if (next.size > patternCells.size) shellHaptic(HapticCue.TICK)
                    patternCells = next
                }
                patternFinger = e.x to e.y
            }
            is RearTouches.Up -> {
                patternActive = false
                patternFinger = null
                if (patternCells.size < BackLock.PATTERN_MIN) {
                    lockMessage = "Join 4 dots"
                    lockWrong = true
                    patternCells = emptyList()
                } else {
                    submitLock(PortalSheet.patternCode(patternCells))
                    return true
                }
            }
        }
        pushLock()
        return true
    }

    /** A PIN key, read from raw contacts so long taps and small touch jitter aren't dropped. */
    private fun pinKeyTouch(e: RearTouches.Event): Boolean {
        val tracking = pinKeyDown >= 0
        if (!sheetUp || !sheetLocked || lockChecking || lockMode() != BackLock.Kind.PIN) {
            pinKeyDown = -1
            pinKeyCancelled = false
            return false
        }
        val readyForPin = motion.settled(e.atMs) != null ||
            motion.interactiveAt(e.atMs)?.let { PortalSheet.progress(it) >= 0.85f && motion.heading } == true
        if (!tracking && (e !is RearTouches.Down || !readyForPin)) return false
        when (e) {
            is RearTouches.Down -> {
                val lens = shellSheet?.lensRight ?: geometry.cutoutUnits
                val key = PortalSheet.keyAt(keypadNow(), e.x, e.y, lens)
                if (key < 0) return false
                pinKeyDown = key
                pinKeyDownX = e.x
                pinKeyDownY = e.y
                pinKeyCancelled = false
                setPressed(PortalSheetPainter.PRESS_KEY + key)
                pokePanel()
            }
            is RearTouches.Move -> {
                if (maxOf(kotlin.math.abs(e.x - pinKeyDownX), kotlin.math.abs(e.y - pinKeyDownY)) > EdgeGestures.SLOP * 2) {
                    pinKeyCancelled = true
                    setPressed(-1)
                }
            }
            is RearTouches.Up -> {
                val key = pinKeyDown
                val cancelled = pinKeyCancelled
                pinKeyDown = -1
                pinKeyCancelled = false
                setPressed(-1)
                if (!cancelled) applyPinKey(key, e.atMs)
            }
        }
        return true
    }

    private fun applyPinKey(key: Int, atMs: Long) {
        shellHaptic(HapticCue.TICK)
        steady(atMs)
        pokePanel()
        if (lockChecking) return
        when (key) {
            PortalSheet.KEY_BACK -> lockEntry.back()
            PortalSheet.KEY_OK -> { submitLock(); return }
            else -> PortalSheet.keyDigit(key)?.let {
                if (lockEntry.add(it)) { lockMessage = null; lockWrong = false }
            }
        }
        pushLock()
    }

    /** A tap on the locked sheet: a key, or off the keypad's side a shut. Under [sheetLock]. */
    private fun lockTap(x: Float, y: Float, atMs: Long) {
        val lens = shellSheet?.lensRight ?: geometry.cutoutUnits
        if (PortalSheet.isLockCloseHit(keypadNow(), x, y)) {
            shutSheet(atMs, null)
            return
        }
        when (lockMode()) {
            BackLock.Kind.PASSWORD -> {
                val kb = PortalSheet.keyboard(lens, kbPage)
                val i = PortalSheet.kbKeyAt(kb, x, y)
                if (i < 0) { if (x < kb.left - 8f) shutSheet(atMs, null) else steady(atMs); return }
                steady(atMs)
                pokePanel()
                if (lockChecking) return
                val key = kb.keys[i]
                when (key.type) {
                    PortalSheet.KbType.CHAR -> {
                        if (lockEntry.add(key.ch)) { lockMessage = null; lockWrong = false }
                        // Shift is for one letter, as a phone's.
                        if (kbPage == PortalSheet.KB_UPPER) kbPage = PortalSheet.KB_LOWER
                    }
                    PortalSheet.KbType.SPACE -> if (lockEntry.add(' ')) { lockMessage = null; lockWrong = false }
                    PortalSheet.KbType.BACK -> lockEntry.back()
                    PortalSheet.KbType.SHIFT -> kbPage = if (kbPage == PortalSheet.KB_UPPER) PortalSheet.KB_LOWER else PortalSheet.KB_UPPER
                    PortalSheet.KbType.MODE -> kbPage = if (kbPage == PortalSheet.KB_SYMBOLS) PortalSheet.KB_LOWER else PortalSheet.KB_SYMBOLS
                    PortalSheet.KbType.OK -> { submitLock(); return }
                }
                pushLock()
            }
            BackLock.Kind.PATTERN -> {
                // Drawn, not tapped (patternTouch): a tap left of the dots shuts, as off any lock.
                if (x < patternNow().square.left - 24f) shutSheet(atMs, null) else steady(atMs)
            }
            else -> {
                val k = keypadNow()
                val key = PortalSheet.keyAt(k, x, y, lens)
                if (key < 0) { if (x < k.keys.first().left - 24f) shutSheet(atMs, null) else steady(atMs); return }
                applyPinKey(key, atMs)
            }
        }
    }

    // A one-use binder belongs to a single fully opened lock pad. No service-wide unlock RPC.
    // Access only under sheetLock. A finger on the manual-entry button always wins.
    private var faceCheck: IRearFaceCheck? = null
    private var rearFaceEnabled = false
    private var faceContact = false
    private var faceHint: String? = null
    private var faceFailures = 0
    private var faceCooldownUntil = 0L

    override fun setRearFaceEnabled(enabled: Boolean) {
        synchronized(sheetLock) {
            if (android.os.Binder.getCallingUid() != eventsUid) return
            rearFaceEnabled = enabled
            if (!enabled) {
                stopFaceCheck()
            } else if (sheetUp && sheetLocked) {
                prepareFaceCheck()
                if (motion.phase == SheetMotion.Phase.OPEN) startFaceCheck()
                else runCatching { sheetClock.execute { restop() } }
            }
        }
    }

    private fun lockBlocked(prompt: Boolean) = panelAod || pocketed || dozing || hiddenOnPurpose ||
        (panelGuarded && !(prompt && panelControlCenter))

    private fun canScanFace() = rearFaceEnabled && events != null && !lockChecking &&
        !lockBlocked(lockPrompt) && !cameraUp() &&
        android.os.SystemClock.elapsedRealtime() >= faceCooldownUntil && lockDemo() == null

    // Draw the scanner during the opening gesture. Only a settled pad may start the camera.
    private fun prepareFaceCheck() {
        faceHint = if (sheetLocked && canScanFace()) "Scanning…" else null
    }

    /** Swallow the entire contact even if the scanner disappears before the finger lifts. */
    private fun faceScreenTouch(e: RearTouches.Event): Boolean {
        if (e is RearTouches.Down) {
            faceContact = sheetUp && sheetLocked && faceHint != null
            if (!faceContact) return false
            val key = keypadNow()
            val y = e.y - PortalSheet.arrivalShift(PortalSheet.progress(motion.position(e.atMs)))
            pokePanel()
            when {
                key.faceKeyHit(e.x, y) -> stopFaceCheck()
                PortalSheet.isLockCloseHit(key, e.x, y) -> shutSheet(e.atMs, null)
            }
        } else if (!faceContact) return false
        if (e is RearTouches.Move && faceHint != null && e.y - touchDownY > 72f &&
            e.y - touchDownY > kotlin.math.abs(e.x - touchDownX)
        ) shutSheet(e.atMs, null)
        if (e is RearTouches.Up) faceContact = false
        return true
    }

    private fun stopFaceCheck(notify: Boolean = true, showPad: Boolean = true) {
        val old = faceCheck
        faceCheck = null
        if (notify && old != null) runCatching { events?.onFaceCheck(old, false) }
        if (faceHint != null) {
            faceHint = null
            if (showPad && sheetUp && sheetLocked) pushLock()
        }
    }

    private fun startFaceCheck() {
        if (faceHint == null || faceCheck != null || beginPending || !sheetUp || !sheetLocked) return
        if (!canScanFace() || lockEntry.length != 0 || patternActive || pinKeyDown >= 0) return stopFaceCheck()
        val client = events ?: return stopFaceCheck()
        val owner = eventsUid
        val now = android.os.SystemClock.elapsedRealtime()
        val generation = synchronized(lockGuard) { rearLock.generation }
        val deadline = now + 4_800L
        val check = object : IRearFaceCheck.Stub() {
            override fun report(status: Int) {
                if (android.os.Binder.getCallingUid() != owner) return
                val token = this
                runCatching {
                    sheetClock.execute {
                        synchronized(sheetLock) {
                            if (faceCheck !== token) return@synchronized
                            if (events !== client || android.os.SystemClock.elapsedRealtime() >= deadline ||
                                !sheetUp || !sheetLocked || motion.phase != SheetMotion.Phase.OPEN ||
                                lockChecking || lockBlocked(lockPrompt)
                            ) {
                                stopFaceCheck()
                                return@synchronized
                            }
                            when (status) {
                                IRearFaceCheck.MATCHED -> {
                                    if (lockDemo() != null || !phoneLocked() || cameraUp() ||
                                        rearLit(rearDisplay()) != true || shellSheet?.up != true ||
                                        lockEntry.length != 0 || patternActive || pinKeyDown >= 0
                                    ) {
                                        stopFaceCheck(notify = false)
                                        return@synchronized
                                    }
                                    val kind = effectiveLockKind(true)
                                    val accepted = synchronized(lockGuard) { rearLock.accept(generation, kind, true) }
                                    stopFaceCheck(notify = false, showPad = !accepted)
                                    if (accepted) finishBackUnlock("rear face", PortalSheetPainter.FACE_UNLOCK_MS)
                                    return@synchronized
                                }
                                IRearFaceCheck.STOPPED -> {
                                    stopFaceCheck(notify = false)
                                    return@synchronized
                                }
                                IRearFaceCheck.FAILED, IRearFaceCheck.UNAVAILABLE -> {
                                    if (status == IRearFaceCheck.FAILED && ++faceFailures >= 3) {
                                        faceFailures = 0
                                        faceCooldownUntil = android.os.SystemClock.elapsedRealtime() + 30_000L
                                    }
                                    stopFaceCheck(notify = false)
                                    return@synchronized
                                }
                                IRearFaceCheck.LOOK -> faceHint = "Look at the camera"
                                IRearFaceCheck.OPEN_EYES -> faceHint = "Open your eyes"
                                IRearFaceCheck.CLOSER -> faceHint = "Move closer"
                                IRearFaceCheck.CENTER -> faceHint = "Center your face"
                                IRearFaceCheck.ALONE -> faceHint = "One face at a time"
                                IRearFaceCheck.STILL -> faceHint = "Hold still"
                                IRearFaceCheck.LIGHT -> faceHint = "Try brighter light"
                                else -> return@synchronized
                            }
                            pushLock()
                        }
                    }
                }
            }
        }
        faceCheck = check
        runCatching {
            client.onFaceCheck(check, true)
            sheetClock.schedule({
                synchronized(sheetLock) { if (faceCheck === check) stopFaceCheck() }
            }, 4_800L, java.util.concurrent.TimeUnit.MILLISECONDS)
        }.onFailure { stopFaceCheck() }
    }

    /** The same sheet animation and guest restoration for either proof. Under sheetLock. */
    private fun finishBackUnlock(method: String, duration: Long = PortalSheetPainter.UNLOCK_MS) {
        faceFailures = 0
        faceCooldownUntil = 0L
        syncBackLock()
        clearLockInput()
        Log.i(TAG, "back lock: unlocked with $method")
        sheetLocked = false
        // Over a covered guest: it shows again, just as it was, and the sheet goes.
        if (lockVeiled || lockPrompt) {
            // The lock leaves first — its glass into a pill, the tick (ShellSheet.unlockFade)
            // — and as the pill goes, what it covered is back behind the sheet and
            // the sheet goes down. No finger does anything on the sheet until then.
            // The sheet only goes away again: nothing comes in under the lock (ShellSheet.bareUntilDown).
            lockPrompt = false
            shellSheet?.unlockFade(reveal = false)
            val wait = (duration * PortalSheetPainter.UNLOCK_GOING).toLong()
            val opening = sheetSession
            val check = checkSession
            fun revealAfterUnlock() {
                if (!sheetUp || sheetLocked || sheetSession != opening || checkSession != check) return
                if (backLocked() || panelAod || pocketed || hiddenOnPurpose) return
                unveil(method)
                shutSheet(android.os.SystemClock.uptimeMillis(), null)
            }
            unlockingUntil = android.os.SystemClock.uptimeMillis() + wait
            runCatching {
                sheetClock.schedule({
                    synchronized(sheetLock) { revealAfterUnlock() }
                }, wait, java.util.concurrent.TimeUnit.MILLISECONDS)
            }.onFailure {
                revealAfterUnlock()
            }
            return
        }
        lockMessage = null
        // The lock leaves (its glass into a pill, the tick), the apps it gated coming in as it goes.
        shellSheet?.unlockFade()
        unlockingUntil = android.os.SystemClock.uptimeMillis() + (duration * PortalSheetPainter.UNLOCK_GOING).toLong()
        // The guest's buttons and sliders back, and the sheet's stops with them (on the clock).
        syncSheetGuest()
        runCatching { sheetClock.execute { restop() } }
    }

    /** The typed code checked by the system, off the reader; the sheet opens on the right one. Under [sheetLock]. */
    private fun submitLock(given: String? = null) {
        stopFaceCheck()
        val code = given ?: lockEntry.text
        if (code.isEmpty()) return
        lockEntry.clear()
        val demo = lockDemo()
        lockChecking = true
        val attempt = ++checkSession
        val generation = synchronized(lockGuard) { rearLock.generation }
        lockMessage = "Checking…"
        lockWrong = false
        pushLock()
        runCatching {
            lockWorker.execute {
                val result = if (demo != null) {
                    Thread.sleep(250)
                    if (code == demoCode(demo)) LockCheck.Result.Right else LockCheck.Result.Wrong
                } else LockCheck.verify(code)
                synchronized(sheetLock) {
                    if (attempt != checkSession) return@synchronized
                    lockChecking = false
                    if (!sheetUp || !sheetLocked) return@synchronized
                    when (result) {
                        LockCheck.Result.Right -> {
                            val stillLocked = phoneLocked()
                            val kind = effectiveLockKind(stillLocked)
                            if (demo != lockDemo() || panelAod || pocketed || hiddenOnPurpose ||
                                !motion.heading || rearLit(rearDisplay()) == false ||
                                (demo == null && !synchronized(lockGuard) { rearLock.accept(generation, kind, stillLocked) })
                            ) {
                                clearLockInput()
                                pushLock()
                                return@synchronized
                            }
                            finishBackUnlock("the phone's code")
                            return@synchronized
                        }
                        LockCheck.Result.Wrong -> { lockMessage = wrongWord(); lockWrong = true }
                        LockCheck.Result.Throttled -> { lockMessage = "Wait, then retry"; lockWrong = true }
                        is LockCheck.Result.Failed -> { lockMessage = "Couldn't check"; lockWrong = true }
                    }
                    pushLock()
                }
            }
        }.onFailure { lockChecking = false; lockMessage = "Couldn't check"; pushLock() }
    }

    /**
     * The keep-alive's look at the lock, with a guest up: the back dark locks it again, and a guest
     * on top of a locked back goes behind the panel (as Panel), so waking it shows the panel.
     */
    private fun lockTick(g: Guest, lit: Boolean) {
        if (!lit) synchronized(lockGuard) { rearLock.dark() }
        if (g.onTop && !lockVeiled && backLocked()) veil(g)
    }

    /**
     * A guest up when the back locks, covered: it stays where it is, on top, but its picture is
     * hidden and no finger reaches it ([forwardOpen], [syncPrivate], [chromeShow]); the code comes
     * over it as the back lights ([watchFrontLock] → [openLockCover]), and the right one shows it
     * again just as it was. Not sent behind the panel: then the code led to the panel, and the app
     * had to be resumed (the owner, 2026-11-08).
     */
    @Volatile private var lockVeiled = false
    /** The cover already came up since the back last lit: shut by a finger, it stays shut. */
    @Volatile private var coverShown = false

    private fun veil(g: Guest) {
        Log.i(TAG, "back lock: locked with ${g.pkg} up — covered")
        lockVeiled = true
        coverShown = false
        chromeHide()
        syncPrivate()
    }

    /**
     * The phone unlocked (the front) while the back's lock is up: it fades away and what it gated
     * comes in under it — the apps, or the covered guest as the sheet goes. Any thread holding no sheet lock.
     */
    private fun openedElsewhere() {
        synchronized(sheetLock) {
            if (!sheetLocked || !sheetUp) return
            Log.i(TAG, "back lock: the phone was unlocked — the code goes")
            stopFaceCheck(showPad = false)
            sheetLocked = false
            invalidateCodeCheck()
            if (lockVeiled || lockPrompt) {
                shellSheet?.bareUntilDown()
                lockPrompt = false
                unveil("the phone is unlocked")
                shutSheet(android.os.SystemClock.uptimeMillis(), null)
                return
            }
            shellSheet?.unlockFade()
            syncSheetGuest()
            runCatching { sheetClock.execute { restop() } }
        }
    }

    /** An open sheet showing the apps turned into the lock: the phone locked under it. Any thread holding no sheet lock. */
    private fun relockSheet() {
        synchronized(sheetLock) {
            if (!sheetUp || sheetLocked) return
            Log.i(TAG, "back lock: the phone locked with the sheet open — the code")
            invalidateCodeCheck()
            refreshLockKind()
            sheetLocked = true
            prepareFaceCheck()
            dropChoice()
            pushLock()
            syncSheetGuest()
            runCatching { sheetClock.execute { restop() } }
        }
    }

    /** The guest shown again: the code given, or the phone unlocked. */
    private fun unveil(why: String) {
        if (!lockVeiled) return
        lockVeiled = false
        Log.i(TAG, "back lock: uncovered — $why")
        syncPrivate()
        if (guest?.onTop == true) chromeShow()
    }

    /**
     * The code asked for over whatever is up, by something the lock holds (a switch, a notification):
     * the keypad comes up over it, and the right code shuts it again, leaving things as they were,
     * unlocked. Any thread holding no sheet lock.
     */
    private fun openLockPrompt(why: String) {
        if (!backLockedNow) return
        // The control centre or list it was asked over stays open under the keypad (ShellLayer.Z_PANES),
        // and takes no finger while the keypad is up (onRearTouch): the code given, they are there, unlocked.
        raiseLock("asked for by $why", prompt = true)
    }

    /** The keypad shuts again once the code is given: it was asked for ([openLockPrompt]), not pulled. */
    @Volatile private var lockPrompt = false

    /** The code over the covered guest, risen as the sheet does, no finger needed. Any thread holding no sheet lock. */
    private fun openLockCover(): Boolean {
        if (!lockVeiled) return false
        return raiseLock("over ${guest?.pkg}")
    }

    /** The keypad risen as the sheet does, no finger needed. Any thread holding no sheet lock. */
    private fun raiseLock(what: String, prompt: Boolean = false): Boolean {
        synchronized(sheetLock) {
            if (sheetUp || cameraUp() || lockBlocked(prompt)) return false
            val s = sheetOrNull() ?: return false
            s.prepareOpen()
            val now = android.os.SystemClock.uptimeMillis()
            lockPrompt = prompt
            sheetLocked = true
            prepareFaceCheck()
            refreshLockKind()
            clearLockInput()
            pushLock(s)
            syncSheetGuest()
            motion.reset()
            motion.setDetents(listOf(0f, PortalSheet.OPEN), now)
            pager.reset()
            sheetLayout().let { pager.stride = it.pageStride; pager.pages = it.pages }
            slide = PortalSheet.Swipe.NONE
            sheetUp = true
            beginPending = true
            driving = false
            gestures?.sheet = true
            dropChoice()
            pressed = -1
            s.page(0f)
            s.sliderDrag(null)
            s.position(0f)
            motion.settle(PortalSheet.OPEN, now)
            Log.i(TAG, "back lock: the code, $what")
            beginOnClock(s)
            return true
        }
    }

    /** The sheet's first rest open, said to the app once (IRearEvents.onPortalOpened): the front's guide ticks it. */
    private val portalOpened = com.newrearui.launcher.data.OnceLatch()

    /** Whatever [motion] now says, carried out. Under [sheetLock]. */
    private fun afterMotion(nowMs: Long) {
        when (motion.phase) {
            SheetMotion.Phase.SETTLING -> { pushPosition(nowMs); if (!beginPending) startAnim() }
            SheetMotion.Phase.SHUT -> sheetDown()
            // Still: no frames for the sheet, but pages still sliding keep theirs.
            else -> {
                if (!pager.settling && !dome.settling) stopAnim(); pushPosition(nowMs)
                if (motion.phase == SheetMotion.Phase.OPEN) {
                    portalOpened.fire { events?.onPortalOpened() != null }
                    if (sheetLocked) startFaceCheck()
                    if (sheetClosePending && sheetCleanDrawer) {
                        cleanCloseAtRest = true
                        shellSheet?.nudge()
                    }
                }
            }
        }
    }

    private fun pushPosition(nowMs: Long) { shellSheet?.position(motion.position(nowMs)) }

    private fun startAnim() {
        val s = shellSheet
        if (s != null) {
            s.nudge()
            return
        }
        if (anim != null) return
        anim = runCatching {
            sheetClock.scheduleAtFixedRate({ animStep() }, SHEET_FRAME_MS, SHEET_FRAME_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        }.getOrNull()
    }

    private fun stopAnim() {
        anim?.cancel(false)
        anim = null
    }

    /** VSync-paced animation tick on [ShellSheet]'s render thread. */
    private fun tickSheetAnim(nowMs: Long): Boolean {
        var shutNow = false
        val more = synchronized(sheetLock) {
            if (!sheetUp) return false
            val s = shellSheet ?: return false
            if (pager.settling) s.page(pager.at(nowMs))
            if (dome.settling) s.domeAt(dome.at(nowMs))
            if (motion.phase == SheetMotion.Phase.SETTLING) {
                s.position(motion.at(nowMs))
                if (motion.phase != SheetMotion.Phase.SETTLING) {
                    if (motion.phase == SheetMotion.Phase.SHUT) shutNow = true
                    else afterMotion(nowMs)
                }
            }
            !shutNow && (motion.phase == SheetMotion.Phase.SETTLING || pager.settling || dome.settling)
        }
        if (shutNow) {
            runCatching {
                sheetClock.execute {
                    synchronized(sheetLock) {
                        if (sheetUp && motion.phase == SheetMotion.Phase.SHUT) afterMotion(nowMs)
                    }
                }
            }
        }
        return more
    }

    /** One frame of a settle — the sheet's, the pages', or both — on [sheetClock]. */
    private fun animStep() {
        try {
            synchronized(sheetLock) {
                if (!sheetUp || (motion.phase != SheetMotion.Phase.SETTLING && !pager.settling && !dome.settling)) { stopAnim(); return }
                if (!sheetAlive()) return
                val now = android.os.SystemClock.uptimeMillis()
                if (pager.settling) shellSheet?.page(pager.at(now))
                if (dome.settling) shellSheet?.domeAt(dome.at(now))
                if (motion.phase == SheetMotion.Phase.SETTLING) {
                    shellSheet?.position(motion.at(now))
                    if (motion.phase != SheetMotion.Phase.SETTLING) afterMotion(now)
                } else if (!pager.settling && !dome.settling) stopAnim()
            }
        } catch (e: Throwable) {
            Log.w(TAG, "portal sheet: settle frame failed: ${e.message}")
        }
    }

    /**
     * The sheet down: shut, its layers ended on [sheetClock] (never the reader — end()
     * may wait for its render thread), fingers back to the edges, and [afterShut] run.
     * Under [sheetLock].
     */
    private fun sheetDown(restart: Boolean = true, forReveal: Boolean = false) {
        sheetSession++
        invalidateCodeCheck()
        unlockingUntil = 0L
        stopFaceCheck(showPad = false)
        stopAnim()
        val wasUp = sheetUp
        sheetUp = false
        beginPending = false
        driving = false
        pressed = -1
        slide = PortalSheet.Swipe.NONE
        sliderPkg = null
        widthPkg = null
        lockPrompt = false
        val prevCloseToken = closeMorphToken
        closeMorphToken = -1
        if (prevCloseToken >= 0) iconOpen.cancel(prevCloseToken)
        val prevFinishToken = finishingMorphToken
        finishingMorphToken = -1
        val prevOpenToken = openMorphToken
        openMorphToken = -1
        openMorphResumeTask = -1
        openInterruptActive = false
        gestures?.launching = false
        if (!forReveal) {
            if (prevFinishToken >= 0) iconOpen.cancel(prevFinishToken)
            if (prevOpenToken >= 0) iconOpen.cancel(prevOpenToken)
            if (prevFinishToken >= 0 || prevOpenToken >= 0) {
                val dropSeq = ++launchSeq
                guarded {
                    synchronized(placing) {
                        if (launchSeq == dropSeq && !sheetUp && guest?.onPrivate == true) {
                            dropGuest("drawer dismissed after interrupted open")
                        }
                    }
                }.apply { isDaemon = true; name = "portal-interrupt-drop"; start() }
            }
        }
        privateDisplay?.abortFinish()
        sheetCleanDrawer = false
        sheetStaticDrawer = false
        val wasLaunching = sheetLaunching
        sheetLaunching = false
        cleanDrawerPkg = null
        cleanDrawerTask = -1
        cleanCloseAtRest = false
        sheetClosePending = false
        shellSheet?.staticArrival(false)
        shellSheet?.hiddenApp(-1)
        if (guest?.onTop == true) syncStrip()
        if (wasLaunching) syncSheetGuest()
        // A DPI or width set while it was up: the app restarts in it now the sheet is not over it.
        if (restart) restartAfterSheet?.let { restartAfterSheet = null; restartGuest(it, "its size changed on the back") }
        else restartAfterSheet = null
        gestures?.sheet = false
        motion.reset()
        pager.reset()
        val then = afterShut
        afterShut = null
        val s = shellSheet ?: return
        if (!wasUp) return
        runCatching {
            sheetClock.execute {
                runCatching { s.end() }.onFailure { Log.w(TAG, "portal sheet: end failed: ${it.message}") }
                then?.let { choice -> guarded { choice() }.apply { isDaemon = true; name = "portal-sheet-choice"; start() } }
            }
        }.onFailure {
            runCatching { s.end() }
        }
    }

    /**
     * Shut at once, no settle, nothing chosen run: the rear is going dark, the panel is
     * hidden, the watch stopped. [sync]: end() on this thread (destroy, which exits next).
     */
    private fun closeSheetNow(why: String, sync: Boolean = false, bannerLeaves: Boolean = false) {
        iconOpen.cancel()
        // The control centre over a guest goes with it, for every same reason.
        controlCenter.closeNow(why, sync)
        notices.closeNow(why, sync, bannerLeaves)
        val s = synchronized(sheetLock) {
            cancelStripVolume()
            if (!sheetUp) return
            Log.i(TAG, "portal sheet: shut — $why")
            dropChoice()
            sheetDown(restart = false)
            shellSheet
        }
        if (sync) runCatching { s?.end() }
    }

    // -- the control centre over a guest, in the shell --------------------------------------
    //
    // ShellControlCenter: pulled from the top edge over a guest on top, as the panel's own is
    // over the panel (which keeps it: over our panel nothing here opens). Its brightness and
    // automatic mode are this service's own calls; its tiles are the app's, through IRearEvents.

    private var rearToast: android.widget.Toast? = null

    private fun showRearToast(message: String) {
        val base = context ?: return
        val dm = base.getSystemService(android.hardware.display.DisplayManager::class.java) ?: return
        val disp = dm.getDisplay(rearDisplay()) ?: return
        val rearCtx = base.createDisplayContext(disp)
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            rearToast?.cancel()
            rearToast = android.widget.Toast.makeText(rearCtx, message, android.widget.Toast.LENGTH_SHORT).also { it.show() }
        }
    }

    private val controlCenter: ShellControlCenter by lazy {
        ShellControlCenter(
            layerStack = ::rearLayerStack,
            geometry = { geometry },
            rear = object : ShellControlCenter.Rear {
                override fun brightness() = rearBrightness()
                override fun auto() = rearAutoBrightness()
                override fun setBrightness(value: Int) = setRearBrightness(value)
                override fun setAuto(on: Boolean) = setRearAutoBrightness(on)
            },
            events = { events },
            onProgress = { strip.sheetOpen(it) },
            locked = { backLockedNow },
            onLocked = { openLockPrompt("a switch over a guest") },
            onCapture = { record -> capture(record) },
            onAutoBlocked = { context?.let { AutoBrightnessFeedback.vibrate(it) } },
            recording = { recordPid > 0 },
            onHaptic = ::shellHaptic,
        ).apply {
            onSwitchToNotices = { dir ->
                if (noticesOpens()) notices.openBySlide(dir)
            }
        }
    }

    /**
     * Whether a pull from the top edge opens the control centre here: over a guest on top
     * only — over our panel the panel's own opens — not with the portal sheet up or coming,
     * and not over the camera we opened. Under [sheetLock] (the touch reader's).
     */
    private fun controlCenterOpens(): Boolean {
        val ok = !sheetUp && !beginPending && guest?.sheetOnTop == true && !cameraUp() && !panelControlCenter
        if (ok && notices.isUp) notices.closeNow("switched to control centre", bannerLeaves = true)
        return ok
    }

    // -- the notifications over a guest, in the shell ----------------------------------------
    //
    // ShellNotices: the list pulled from the top edge's right half, over a guest or the panel on
    // any of its pages, and the banner as one arrives, over either. The only ones there are.

    private val notices: ShellNotices by lazy {
        ShellNotices(
            layerStack = ::rearLayerStack,
            geometry = { geometry },
            onDismissed = { key -> events?.onNoticeDismissed(key) },
            onProgress = { strip.sheetOpen(it) },
            redact = { backLockedNow && !lockedNoticeText },
            onLockedTap = { openLockPrompt("a notification") },
            lit = { rearLit(rearDisplay()) != false },
            onNeedFace = { ensureShellFaces() },
            onHaptic = ::shellHaptic,
        ).apply {
            onSwitchToControlCenter = { dir ->
                if (!sheetUp && !beginPending && guest?.sheetOnTop == true && !cameraUp() && !panelControlCenter) {
                    controlCenter.openBySlide(dir)
                } else if (!sheetUp && !beginPending && guest?.sheetOnTop != true && !cameraUp()) {
                    runCatching { events?.onPanelOpenControlCenterSlide(dir) }
                }
            }
        }
    }
    @Volatile private var noticesOn = true
    @Volatile private var noticesPop = true

    /**
     * Whether a pull from the top edge opens the list: works both unlocked and locked
     * (over the panel or over a guest), blocked only when another overlay/camera/control
     * centre owns the screen or the panel is dozing/pocketed. Under [sheetLock].
     */
    private fun noticesOpens(): Boolean {
        val ok = PortalAction.noticesOpen(
            panelAod = panelAod,
            dozing = dozing,
            pocketed = pocketed,
            guestOnTop = guest?.onTop == true,
            blocked = sheetUp || beginPending || cameraUp() ||
                (guest?.onTop != true && panelControlCenter),
        )
        if (ok && controlCenter.isUp) controlCenter.closeNow("switched to notifications")
        return ok
    }

    override fun setNotices(list: android.os.Bundle?, pop: String?) {
        val items = notices.items(list)
        if (pop.isNullOrEmpty() || !noticesPop) return
        val item = items.firstOrNull { it.key == pop } ?: return
        // Whatever is on the rear, and with the slider up too, as a notification always showed;
        // only not over something of the shell's own, nor the camera.
        val shows = synchronized(sheetLock) {
            noticesOn && !sheetUp && !beginPending && !cameraUp() && !controlCenter.isUp && !notices.isUp
        }
        if (shows) notices.pop(item)
    }

    override fun setQuickStates(states: BooleanArray?, reachable: Boolean) {
        controlCenter.quickStates(states ?: return, reachable)
    }

    override fun setQuick(which: String, on: Boolean) {
        val cmd = when (which) {
            "silent" -> "cmd notification allow_dnd $PKG"
            "bluetooth" -> "cmd bluetooth_manager ${if (on) "enable" else "disable"}"
            "wifi" -> "cmd wifi set-wifi-enabled ${if (on) "enabled" else "disabled"}"
            "data" -> "svc data ${if (on) "enable" else "disable"}"
            else -> return
        }
        Log.i(TAG, "quick $which -> $on: ${exec(cmd)}")
    }

    override fun setRearBrightness(value: Int) {
        val v = value.coerceIn(1, 255)
        // Manual first, or an automatic mode would take the value straight back.
        exec("[ \"$(settings get secure sub_display_screen_brightness_mode)\" = 0 ] || settings put secure sub_display_screen_brightness_mode 0; settings put system sub_display_screen_brightness $v")
    }

    override fun removeXiaomiRearApp(): Boolean {
        val out = exec("pm uninstall -k --user 0 ${Panel.XIAOMI_REAR_APP}")
        Log.i(TAG, "remove ${Panel.XIAOMI_REAR_APP}: $out")
        if (out.contains("Success")) return true
        // HyperOS 4 (Android 17) refuses that from shell: "only root can delete system app
        // for a particular user", and `pm disable-user` is refused too ("Cannot disable
        // system packages"). Suspending is still allowed, and a suspended rear-screen app
        // cannot bring its launcher up — measured: the lit rear display then shows nothing
        // of Xiaomi's but its two invisible gesture strips. Its launcher may already be up,
        // and suspension does not take down what is running, so it is stopped as well.
        // restoreXiaomiRearApp() already lifts a suspension.
        val suspended = exec("pm suspend --user 0 ${Panel.XIAOMI_REAR_APP}")
        Log.i(TAG, "suspend ${Panel.XIAOMI_REAR_APP}: $suspended")
        if (!suspended.contains("suspended state: true")) return false
        exec("am force-stop ${Panel.XIAOMI_REAR_APP}")
        return true
    }

    override fun restoreXiaomiRearApp(): Boolean {
        val out = exec("pm install-existing --user 0 ${Panel.XIAOMI_REAR_APP}")
        Log.i(TAG, "restore ${Panel.XIAOMI_REAR_APP}: $out")
        // Installed is not the same as allowed to run. A phone that kept this app out of
        // the way by SUSPENDING it (through shell, the other common workaround) gets it
        // back still suspended — present, dead, and looking exactly like a failed
        // restore. Seen on the Xiaomi: suspendingPackage=com.android.shell survived the
        // uninstall, the reinstall and a reboot. Shell suspended it, so shell may lift it.
        val lifted = exec("pm unsuspend --user 0 ${Panel.XIAOMI_REAR_APP}")
        Log.i(TAG, "unsuspend ${Panel.XIAOMI_REAR_APP}: $lifted")
        return out.contains("installed for user", ignoreCase = true) || out.contains("Success")
    }

    /**
     * Rebuild the panel, at most once per [REPLACE_COOLDOWN_MS].
     *
     * The cooldown is insurance against a fight rather than a normal-path delay. A single
     * takeover — the ordinary case — is recovered on the very next tick. But if the system
     * is REPEATEDLY bringing its own rear-screen launcher forward, replacing every tick
     * would put the panel and HyperOS in a visible tug of war, and losing that contest
     * slowly is better than losing it at six-second intervals in front of the user.
     *
     * Deliberately not a strike counter that gives up. It gives up on nothing: the panel
     * is meant to be there, and it keeps asking for as long as the app is running.
     */
    private fun replace(displayId: Int, why: String) {
        // A keep-alive interrupted by hide() mid-tick must not re-place the hidden panel.
        if (Thread.currentThread().isInterrupted || hiddenOnPurpose) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastReplaceAt < REPLACE_COOLDOWN_MS) return
        lastReplaceAt = now
        Log.w(TAG, "keep-alive: $why — re-placing")
        show(lastPayload, displayId)
    }

    /**
     * Keeps the panel placed from INSIDE the Shizuku service, on its own thread.
     *
     * RearPanelService already runs a 20s watchdog doing the same job, and this does
     * not replace it — it survives what that one cannot. That watchdog lives in the
     * app process, so it dies with the app: an `adb install` (pm install -r kills the
     * app), a low-memory kill, or MIUI's background management all leave the panel
     * dead with nothing left running to notice. Observed exactly that on device — no
     * app process, no services, panel gone, and no path back without user action.
     *
     * This thread lives in Shizuku's user-service process at shell uid, which Shizuku
     * manages independently of the app's lifecycle, so it keeps checking through all
     * of the above.
     *
     * The two guards match the app-side watchdog's, for the same reasons:
     *   - nothing happens while the keyguard is up, because re-placing means `am start`
     *     on display 0, which on a locked phone draws over the lock screen and wakes
     *     the main display;
     *   - only a definite "not composited on the rear" triggers a re-place, so an
     *     unparseable dump or a momentary gap does not restart a healthy panel.
     */
    private fun startKeepAlive(displayId: Int) {
        if (keepAlive?.isAlive == true) return
        // A service starting: anything its predecessor left on the freezer's list comes off.
        syncNoRestrict()
        keepAlive = guarded {
            while (!Thread.currentThread().isInterrupted) {
                try {
                    Thread.sleep(KEEPALIVE_MS)
                    // No keyguard skip. It was here because a respawn woke the main
                    // screen — RearActivity carried FLAG_TURN_SCREEN_ON and is created
                    // on display 0 before being moved. The flag is gone and the wake is
                    // now aimed at the rear display alone, so the watchdog can do its
                    // job while the phone is asleep, which is exactly when the panel
                    // needs it: double-tapping the rear display awake and finding
                    // nothing there was this skip.
                    
                    // NOTHING TO RECOVER ON A DISPLAY THAT IS OFF ON PURPOSE. Every
                    // reading below is about where the panel is being composited, and a
                    // dark display composites nothing of ours and often something of
                    // MIUI's — which reads as "taken" and gets the panel re-placed, and
                    // re-placing wakes it. Skipping the tick is also simply correct: the
                    // panel cannot be in the wrong place on a screen nobody can see, and
                    // the moment anything lights it again this resumes.
                    // Except over a guest on top: the panel's own sleep timer runs out behind
                    // it, and skipping would stop the guest being watched at all. A rear that
                    // is really dark shows here as nothing on top (GUEST_BEHIND).
                    // The touch watch's safety net: a getevent that died is restarted here.
                    syncTouchWatch()
                    // The guest hold's net under its display listener: see GuestHold.
                    syncGuestHold()
                    if (dozing && guest?.onTop != true) continue

                    // The App Portal's guest first: its own rule (GuestGate), and the usual
                    // recovery below only when that rule says so.
                    val g = guest
                    if (g != null && g.onPrivate) {
                        if (privateTick(g, displayId)) continue
                    } else if (g != null) {
                        val entry = GuestTask.byId(exec("am stack list"), g.task)
                        // The guest's window may belong to another package — a permission
                        // dialog, a chooser — started into its task; on top, that is still
                        // the guest, not something that has taken the rear.
                        val taskTop = entry?.top?.substringBefore('/')?.takeIf { it.isNotEmpty() }
                        val rear = rearPhysicalId()
                        // known: SurfaceFlinger shortens long layer names with [...], and a
                        // shortened one is matched back to whichever of these it starts.
                        val known = listOfNotNull(g.pkg, PKG, taskTop)
                        val top = SurfaceDump.topPackage(
                            exec("dumpsys SurfaceFlinger"),
                            isRear = { id -> if (rear != null) id == rear else id.endsWith(REAR_PHYSICAL_ID_SUFFIX) },
                            known = known,
                        ).let { if (it != null && it == taskTop) g.pkg else it }
                        val tick = GuestGate.tick(
                            g.pkg, entry != null, entry?.display == displayId, top, PKG,
                            hiddenOnFront = g.hiddenOnFront, onFront = entry?.display == 0,
                            frontLocked = { keyguardShowing() },
                        )
                        // Mid-launch, the guest is the launch's: only a gone one is acted on,
                        // and that is checked again under the lock, after the launch.
                        if (!g.placed && tick != GuestGate.Tick.GUEST_GONE) continue
                        when (tick) {
                            GuestGate.Tick.GUEST_ON_TOP -> {
                                // Compare-and-set against this reading: a launch or a guest
                                // action since it was taken wins.
                                // A hidden flag here is stale (it is on the rear): cleared with it.
                                if ((!g.onTop || g.hiddenOnFront) &&
                                    guestRef.compareAndSet(g, g.copy(onTop = true, hiddenOnFront = false))) {
                                    syncGuestHold()
                                    syncSheetGuest()
                                }
                                // Every tick, but a comparison unless something changed (or a
                                // refused command is due a retry).
                                syncDensity("${g.pkg} is on top")
                                // Its bounds drifted from the display's (a relayout, the app's own
                                // doing): shaped again. Under the lock, if it is still the guest.
                                // A few times, not forever: a guest that will not take it is left
                                // as it is until its task or density changes (GuestShape.GiveUp).
                                val key = placeKey(g.task, g.pkg)
                                if (GuestShape.drifted(entry?.bounds, GuestShape.full(geometry))) {
                                    if (driftTries.attempt(key)) synchronized(placing) {
                                        if (guest?.task == g.task) shapeGuest(g.task, g.pkg, "its bounds drifted to ${entry?.bounds}")
                                    } else if (driftTries.announce(key)) {
                                        Log.w(TAG, "portal: ${g.pkg}'s bounds still ${entry?.bounds} after $PLACE_TRIES reshapes — " +
                                            "left as they are until its task or density changes")
                                    }
                                } else if (entry?.bounds != null) driftTries.placed(key)
                                if (guest?.let { it.task == g.task && it.onTop } == true) {
                                    chromeShow()
                                    readRearGuestHold(displayId)
                                }
                                continue
                            }
                            GuestGate.Tick.GUEST_BEHIND -> {
                                rearGuestHolds = false
                                // Behind the panel, it is no longer on top. On a dark rear
                                // (top null) only the frame goes: nothing has covered it, and
                                // it is on top again the moment the display lights.
                                // A hidden flag on a guest that is on the rear is stale (it came
                                // back some other way than Resume): cleared in the same swap.
                                val stale = g.hiddenOnFront && entry?.display == displayId
                                val covered = top != null && g.onTop
                                if ((covered || stale) &&
                                    guestRef.compareAndSet(g, g.copy(onTop = g.onTop && !covered, hiddenOnFront = g.hiddenOnFront && !stale)) &&
                                    covered) {
                                    syncGuestHold()
                                    syncSheetGuest()
                                }
                                syncDensity("${g.pkg} is behind")
                                chromeHide()
                                // A dark rear: nobody can see or touch a sheet up there.
                                if (top == null) closeSheetNow("the rear is dark")
                                // The panel back in front after the camera was: somebody closed it.
                                // Never seen in front: forgotten, or no sheet opens over a guest
                                // behind the panel ever again (cameraUp).
                                if (top == PKG) {
                                    val launch = cameraLaunchedAt
                                    if (cameraLaunched && cameraWasOnTop) closeCamera(launch) else forgetUnseenCamera(launch)
                                }
                                continue
                            }
                            // The front unlocked over a guest hidden there by Panel.
                            GuestGate.Tick.GUEST_EXPOSED -> {
                                synchronized(placing) { unhideIfExposed("the front was unlocked") }
                                continue
                            }
                            // Checked again under the lock: this reading may predate a launch
                            // that has since placed (or replaced) the guest, and ending that
                            // one would undo it.
                            GuestGate.Tick.GUEST_GONE -> {
                                rearGuestHolds = false
                                synchronized(placing) {
                                    val now = guest
                                    val at = now?.let { GuestTask.byId(exec("am stack list"), it.task)?.display }
                                    // Hidden on the front by Panel is not gone.
                                    val still = at == displayId || (at == 0 && now?.hiddenOnFront == true)
                                    // A DARK rear stays dark: the panel's task is already behind,
                                    // and is simply revealed. Gone too, it is relaunched on the
                                    // next tick that finds it so. Decided by the display itself,
                                    // not by `dozing`: the panel's sleep timer runs out behind a
                                    // guest while the guest keeps the rear lit, and a rear that
                                    // went dark with the power button was never "dozing" at all.
                                    if (now != null && !still) {
                                        if (rearLit(displayId) == true) endGuest("its task left the rear")
                                        else dropGuest("its task left the rear, the rear dark")
                                    }
                                }
                                continue
                            }
                            // Something else has the rear; the usual recovery below puts the
                            // panel over it, and the frame has nothing to frame.
                            GuestGate.Tick.USUAL -> {
                                chromeHide()
                                // And it is shown at the display's own density, not the guest's.
                                syncDensity("another app has the rear", thirdOnTop = true)
                                // The usual recovery re-places, which wakes: not on a panel
                                // asleep on purpose.
                                if (dozing) continue
                            }
                        }
                    }

                    // ONE reading per tick. Each call is a full `dumpsys SurfaceFlinger`,
                    // and the old code asked twice per tick for two of its branches —
                    // which also meant the two answers could disagree across the gap.
                    when (val where = panelWhere()) {
                        // Definitely on the main display: a move is enough, and a move
                        // is cheap and invisible. Never relaunch for this.
                        Where.MAIN -> ensureOnRear(displayId)

                        // Alive, and behind whatever has taken the rear display. A move
                        // cannot fix this — the task is already on the right display, it
                        // is simply not on top — so it needs the full placement, which
                        // goes out through display 0 and comes back to the front.
                        //
                        // This is the case that had no branch. HyperOS puts its own
                        // rear-screen launcher up and our panel goes on existing behind
                        // it: task alive, service running, nothing composited, every
                        // check reporting health, and the user looking at a clock.
                        Where.DISPLACED -> {
                            // Something is in front of the panel. If we put it there,
                            // note that it actually arrived — see closeCamera.
                            if (cameraLaunched) cameraWasOnTop = true
                            // THE CAMERA WE OPENED IS NOT A STRANGER. It is in front because the
                            // camera button put it there, and re-placing the panel over it closed
                            // it — at once, or whenever this tick came round ("it just dismisses
                            // itself after 5-10 seconds", the owner, 2026-11-16; measured: opened
                            // 02:41:21.307, re-placed 21.942). Anything else in front is still
                            // what this branch is for.
                            if (cameraInFront(displayId)) Unit
                            else replace(displayId, "rear display taken")
                        }

                        // Composited nowhere AND no task: genuinely gone, relaunch.
                        // The task check is what makes this safe — "composited nowhere"
                        // on its own is also what a blanked display reports, and
                        // relaunching on that turned every screen-off into an `am start`
                        // on display 0.
                        Where.NOWHERE -> if (taskId() <= 0) {
                            replace(displayId, "no panel and no task")
                        }

                        // Back in front, and the camera was ahead of us until now:
                        // that is somebody closing it. Nothing else did.
                        Where.REAR -> {
                            adoptPlaced(displayId, "keep-alive")
                            val launch = cameraLaunchedAt
                            if (cameraLaunched && cameraWasOnTop) closeCamera(launch) else forgetUnseenCamera(launch)
                        }
                    }
                } catch (e: InterruptedException) {
                    return@guarded
                } catch (e: Throwable) {
                    // Any of it, an Error too: a keep-alive that dies leaves the rear unwatched
                    // (and once took the process with it).
                    Log.e(TAG, "keep-alive tick failed", e)
                }
            }
        }.apply { isDaemon = true; name = "rear-keepalive"; start() }
    }

    /** Cheap targeted read — `dumpsys window` in full is megabytes. */
    private fun keyguardShowing(): Boolean =
        exec("dumpsys window | grep -m1 isKeyguardShowing").contains("true")

    /**
     * Moves [task] onto [displayId], and reports whether the command itself complained.
     *
     * `am display move-stack`, NOT `service call activity_task <n>`.
     *
     * This app used to issue binder transaction 50 directly, on the basis that 50 was
     * IActivityTaskManager#moveRootTaskToDisplay. Transaction numbers are assigned by
     * position in the AIDL, so they are not an ABI — they shift whenever a method is
     * added or removed above them. Android 16 shifted this one, and the failure mode was
     * the worst kind: `service call` does no type checking, so the call still returned a
     * success parcel (exception code 0) while doing nothing at all, and every check we
     * had downstream reported a panel that was simply never placed.
     *
     * The named command cannot drift like that. It has existed since Android 8, it is
     * resolved by name, and it prints a stack trace when it is unhappy instead of
     * silently succeeding.
     *
     * Not kept as a fallback, either: whatever slot 50 holds now is unknown, and calling
     * an arbitrary method on the activity manager because it once meant something else
     * is not a fallback, it is a loaded gun.
     */
    private fun moveToDisplay(task: Int, displayId: Int): Boolean {
        if (GuestTask.byId(exec("am stack list"), task)?.display == displayId) return true
        val out = exec("am display move-stack $task $displayId")
        val failed = out.contains("Exception", ignoreCase = true) ||
            out.contains("Error", ignoreCase = true)
        if (failed) Log.e(TAG, "move task=$task -> display=$displayId refused: $out")
        // Whatever arrives on the back types on the back: asked again on every arrival, so a
        // policy somebody put back does not stay put back.
        else if (displayId != 0) RearKeyboard.showOn(displayId)
        return !failed
    }

    /** What a checked command came to. */
    private sealed interface Run {
        /** Ran, exit 0, no error printed. */
        data class Ok(val out: String) : Run
        /** Ran and said no: non-zero exit, or an error / exception printed. Known not to have happened. */
        data class Refused(val out: String) : Run
        /** Interrupted, or never started: it may or may not have happened. */
        data object Unknown : Run
    }

    /**
     * [exec] for where a failure must not pass for success, and refused must not pass for unknown.
     *
     * A leftover interrupt flag on the calling thread (the keep-alive's, say) used to make
     * waitFor() throw AFTER the command had completed, which read as Unknown forever. So the
     * flag is taken off before waiting, the command is classified by what it really did, and
     * the flag is put back afterwards for the thread's next sleep to see.
     */
    private fun execChecked(cmd: String): Run {
        var interrupted = false
        try {
            val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
            val out = BufferedReader(InputStreamReader(p.inputStream)).use { it.readText() }.trim()
            if (Thread.interrupted()) interrupted = true
            var code: Int? = null
            while (code == null) {
                try {
                    code = p.waitFor()
                } catch (e: InterruptedException) {
                    interrupted = true
                    // Finished all the same: its outcome is known. Still running: unknown.
                    if (!p.isAlive) code = p.exitValue() else return Run.Unknown
                }
            }
            // Error text only means a refusal from wm; `settings get` may legitimately print anything.
            val errorText = cmd.startsWith("wm ") &&
                (out.contains("Exception", ignoreCase = true) || out.contains("Error", ignoreCase = true))
            return if (code != 0 || errorText) {
                Log.w(TAG, "exit $code: $cmd: ${out.take(200)}")
                Run.Refused(out)
            } else Run.Ok(out)
        } catch (e: Exception) {
            Log.e(TAG, "exec failed: $cmd", e); return Run.Unknown
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    /** Runs via `sh -c` so PATH resolves am/service/input in the forked process. */
    private fun exec(cmd: String): String = try {
        val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
        val out = BufferedReader(InputStreamReader(p.inputStream)).use { it.readText() }
        p.waitFor()
        out.trim()
    } catch (e: InterruptedException) {
        // Kept, so the keep-alive's next sleep sees it and the thread ends as asked.
        Thread.currentThread().interrupt(); ""
    } catch (e: Exception) {
        Log.e(TAG, "exec failed: $cmd", e); ""
    }

    private companion object {
        /**
         * Asks the system for no animation of its own as an app starts on the back: the change
         * is covered by ours (GuestCurtain), and its slide under that was still seen moving.
         */
        private const val NO_SLIDE = "--activity-no-animation"
        /** The rear display's power group — see rearPowerGroup. */
        const val REAR_POWER_GROUP = 1
        /** The rear's size unread: how long the 17 Pro's stands in before it is asked again. */
        const val GEOMETRY_RETRY_MS = 60_000L
        /** After a failed re-read of display 1's density, how long before the next exec. */
        const val REREAD_BACKOFF_MS = 30_000L
        /** after a direct start on the rear display, before believing it took */
        private const val DIRECT_START_SETTLE_MS = 1_200L
        private val REPORT = """
echo "device: $(getprop ro.product.marketname) / $(getprop ro.product.model) / $(getprop ro.product.device)"
echo "os: HyperOS $(getprop ro.mi.os.version.name) $(getprop ro.mi.os.version.incremental) | android $(getprop ro.build.version.release) | region $(getprop ro.miui.region) | build $(getprop ro.build.version.incremental)"
echo "rear display: $(wm size -d 1 2>/dev/null | tr -d '\n') $(wm density -d 1 2>/dev/null | tr -d '\n')"
echo "physical ids: $(dumpsys display 2>/dev/null | grep -E 'mDisplayId=|mPrimaryDisplayDevice=' | head -8 | tr -s ' ' | tr '\n' ' ')"
echo "composited: $(dumpsys SurfaceFlinger 2>/dev/null | grep -oE 'Display [0-9]+ \((active|inactive)\) HWC layers' | tr '\n' ' ')"
echo "props: cover_mode=$(getprop persist.sys.dual_screen_cover_mode_enable) multidisplay_type=$(getprop persist.sys.muiltdisplay_type)"
echo "settings: subscreen_display_time=$(settings get system subscreen_display_time) rear_doze_always_on=$(settings get secure rear_doze_always_on) doze_always_on=$(settings get secure doze_always_on) stay_on_while_plugged_in=$(settings get global stay_on_while_plugged_in)"
echo
echo "packages that could own the rear screen:"
for p in $(pm list packages -u 2>/dev/null | sed 's/package://' | grep -iE 'subscreen|mirror|rearscreen|backscreen|tgwgroup' | sort -u); do
  st=$(dumpsys package ${'$'}p 2>/dev/null | grep -E 'User 0:|installed=|suspended=' | head -1 | tr -s ' ')
  echo "  ${'$'}p:${'$'}st"
done
echo
echo "system apps around the rear display: factory build or installed update (code path), and version:"
for p in com.xiaomi.subscreencenter com.xiaomi.mirror com.android.systemui miui.systemui.plugin com.miui.securitycenter com.xiaomi.misubscreenui; do
  cp=$(dumpsys package ${'$'}p 2>/dev/null | grep -E '^ *codePath=' | head -1 | sed 's/ *codePath=//')
  vn=$(dumpsys package ${'$'}p 2>/dev/null | grep -E '^ *versionName=' | head -1 | sed 's/ *versionName=//')
  [ -n "${'$'}cp" ] && echo "  ${'$'}p: ${'$'}vn @ ${'$'}cp"
done
echo "system apps running an installed update:"
pm list packages -s -f 2>/dev/null | grep '/data/app/' | sed 's/.*=//' | sort | xargs -n 5 | sed 's/^/  /'
echo
echo "proximity sensors (the panel's pocket mode wants the one on the back):"
dumpsys sensorservice 2>/dev/null | grep -i prox | grep -viE 'connection|active' | cut -c1-120 | sed 's/^/  /' | head -6
echo
echo "rear launcher components registered:"
dumpsys package 2>/dev/null | grep -oiE '[a-z0-9_.]+/[a-z0-9_.]*Sub[sS]creen[a-zA-Z]*Launcher[a-zA-Z]*' | sort -u | head -8
echo
echo "rear-display settings:"
for ns in system global secure; do settings list ${'$'}ns 2>/dev/null | grep -iE 'subscreen|sub_screen|rear_display|back_screen|rearscreen' | grep -v theme_rear_widget | sed "s/^/  ${'$'}ns: /"; done
echo
echo "--- waking the rear display, then watching it for 16 seconds ---"
logcat -c 2>/dev/null
input -d 1 keyevent KEYCODE_WAKEUP
sleep 3
echo "hold-screen window per display:"
dumpsys window 2>/dev/null | grep -E 'Display: mDisplayId=|mHoldScreenWindow' | tr '\n' ' ' | sed 's/  Display:/\n  Display:/g'; echo
echo "power groups (global, group 0, group 1):"
dumpsys power 2>/dev/null | grep -E 'mWakeLockSummary|mUserActivitySummary' | tr '\n' ' '; echo
dumpsys power 2>/dev/null | sed -n '/Secondary display power state/,/mAlwaysWakeUp/p'
for i in 1 2 3 4 5 6 7 8; do s=$(dumpsys display 2>/dev/null | grep -E 'mScreenState=' | sed 's/.*=//' | tr '\n' ' '); echo "  t=$((i*2))s screens(front,rear)=[${'$'}s]"; sleep 2; done
echo
echo "framework log since the wake (power / cover / rear):"
logcat -d 2>/dev/null | grep -E 'DualScreenCover|Going to sleep|Waking up|turned OFF|groupId\\[1\\]|Rear screen|SecondaryDisplay|goToSleep|userActivity.*displayId=1|subscreen_display_time' | grep -viE 'BrightnessEvent|MultiFinger|acquireWakeLock|releaseWakeLock|extCmdAndArgs' | tail -30
echo
echo "the panel's own log since the wake:"
logcat -d 2>/dev/null | grep -E 'NewRearUiRear|NewRearUiPoll' | grep -vE 'double tap: hidden' | tail -25
echo
echo "wake locks:"
dumpsys power 2>/dev/null | sed -n '/^Wake Locks:/,/^${'$'}/p' | head -12
"""

        /**
         * Tail of the 17 Pro's rear panel physical display id (local:4630946949513469332).
         * Only the fallback now, for when [rearPhysicalId] cannot read the real one: it
         * is the 17 Pro's panel, and nothing says another phone's rear display ends in it.
         */
        const val REAR_PHYSICAL_ID_SUFFIX = "332"

        /**
         * How often the panel's presence is checked. Both this and RearPanelService's
         * watchdog may re-place, and show() is idempotent when the panel is healthy (it
         * short-circuits to update+wake), so a tick that overlaps the other costs one dumpsys.
         *
         * Was 20s, which is a long time to look at the wrong screen. A tick is one
         * `dumpsys SurfaceFlinger` — measured at 40ms on this device — so at six seconds
         * this costs under one per cent of one core, and it used to spend two of those
         * calls per tick in some branches where it now spends one.
         *
         * The number is a trade against how long a failure is visible, not against
         * battery in any meaningful sense.
         */
        const val KEEPALIVE_MS = 6_000L

        /** The shortest gap between two full rebuilds. See replace(). */
        const val REPLACE_COOLDOWN_MS = 15_000L

        /** Corrective moves to try before evicting a panel stuck on the main display. */
        const val MAX_STRAND_STRIKES = 3

        const val TAG = "NewRearUiRear"

        /** Global setting holding the density crash marker; see syncDensity's KDoc. */
        const val DENSITY_MARKER = "newrearui_rear_density"

        /** MIUI's camera, and the exact flags its own sub-screen launcher uses. */
        private const val CAMERA_COMPONENT = "com.android.camera/.Camera"

        /** The same app, without the component, for releasing it again. */
        private const val CAMERA_PACKAGE = "com.android.camera"
        /** The longest a band-tap watch runs, in case the camera's end is never seen. */
        private const val BAND_WATCH_MS = 30 * 60_000L
        /** How long Back gets to close the camera before its task is removed instead. */
        private const val BACK_SETTLE_MS = 900L
        private const val CAMERA_PREVIEW_BACK_MS = 320L
        /** How long a raised panel gets to draw before Back is sent instead. */
        private const val CAMERA_PANEL_RAISE_MS = 700L
        /** How long a camera that just took the rear gets to draw before the cover is taken. */
        private const val CAMERA_DRAW_WAIT_MS = 600L
        private const val CAMERA_NATIVE_CLOSE_MS = 900L
        /** A camera launch not seen in front of the panel by then, with the panel in front, is over. */
        private const val CAMERA_UNSEEN_MS = 5_000L
        /** How long Resume gives the panel to step back before the guest goes through the front. */
        private const val STEP_BACK_LIMIT_MS = 1_200L
        /** How often Resume looks at the rear's top while the panel steps back. */
        private const val STEP_BACK_POLL_MS = 100L

        /** How long a moved guest must survive before it counts as placed. */
        private const val GUEST_SURVIVE_MS = 2_000L
        /** The longest a launch waits for an app's startup screens to settle. */
        private const val GUEST_SETTLE_LIMIT_MS = 6_000L
        /** Between looks for an arriving guest's first draw: each look is a dumpsys of its own (~100 ms). */
        private const val DRAWN_POLL_MS = 20L
        /** The keep-alive's goes at reshaping a guest before it is left as it is (logged once). */
        private const val PLACE_TRIES = 3
        /** How long after a Back key a private guest is watched for closing, and how often. */
        private const val BACK_WATCH_MS = 800L
        private const val BACK_WATCH_POLL_MS = 24L
        /** Not asked to be visible: how long its task is given to go, before it counts as moved behind. */
        private const val BACK_GONE_MS = 300L
        /** How long a panel just uncovered gets to draw before the picture over it slides off. */
        private const val PANEL_LIVE_MS = 120L
        /** After a change that relayouts a private guest, how long before where it stands is read. */
        private const val APP_RECT_SOON_MS = 500L
        /** A start on a private display that shows no task by then is taken as refused. */
        private const val PRIVATE_NO_TASK_MS = 2_000L
        /** How long a task removed for a relaunch is waited for, in looks. */
        private const val RELAUNCH_POLLS = 10
        private const val RELAUNCH_POLL_MS = 50L
        /** How often a start on a private display looks for its task (`am stack list`, ~30 ms). */
        private const val START_POLL_MS = 50L
        /** Rows read for the keyboard: half, a 2 px step at its top edge. */
        private const val KEYBOARD_SCALE = 0.5f
        private const val STRIP_SAMPLE_SCALE = 0.25f
        private const val BLACK = 0xFF000000.toInt()
        /** The sheet's settle, a frame at a time. */
        private const val SHEET_FRAME_MS = 8L
        private const val SIDEBAR_ACTION_DELAY_MS = 390L
        private val DEFAULT_WHOLE_REAR = setOf("org.nixgame.ruler")
        /** No rear touchscreen found: how long before getevent is asked again. */
        private const val TOUCH_RETRY_MS = 60_000L
        /** A touch watch that ends sooner than this is suspect: its device path is asked again. */
        private const val TOUCH_SHORT_LIFE_MS = 1_000L
        /** The font did not load: how long before it is tried again. */
        private const val SHEET_FONT_RETRY_MS = 60_000L
        /** The guest's icon on the sheet's Resume is rasterised this big (drawn at PortalSheet.APP_MARK). */
        private const val GUEST_ICON_PX = 192

        /** The least time between two pokes keeping the panel awake under the sheet. */
        private const val POKE_EVERY_MS = 1_000L
        /** A capture waits this long for the control centre to have gone from the picture. */
        private const val CAPTURE_CLEAR_MS = 500L
        /** A recording's longest, the owner's minute. */
        private const val RECORD_SECONDS = 60
        private const val RECORD_POLL_MS = 400L
        private const val RECORD_SETTLE_MS = 400L
        /** How often the front is looked at for the back's lock ([watchFrontLock]). */
        private const val FRONT_WATCH_MS = 750L
        /** A width tapped on its track: its box shown this long, then faded. */
        private const val WIDTH_FLASH_MS = 700L
        /**
         * What may go into a shell command as a package or a component: these come from
         * the app's config and from dumps, and this service runs them at shell uid.
         */
        private val PACKAGE_NAME = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+""")
        /**
         * A component as `cmd package resolve-activity --brief` prints it. The class may be an
         * inner one, with a `$` in its name: YouTube's launcher is `.app.honeycomb.Shell$HomeActivity`,
         * and without the `$` here it was taken for no launcher at all — the app never opened on
         * the back (the owner, 2026-11-11). Always handed to the shell quoted ([shellQuote]): a
         * bare `$Name` there is a variable, and comes out empty.
         */
        private val COMPONENT = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+/[A-Za-z0-9_.$]+""")

        /** NEW_TASK | SINGLE_TOP | EXCLUDE_FROM_RECENTS | RESET_TASK_IF_NEEDED | CLEAR_TASK */
        private const val CAMERA_FLAGS = "0x30a08000"
        /**
         * This build's own app id. A debug build is com.newrearui.launcher.dev, installed
         * beside the release, and with the release's id written here a debug build
         * started, fed and finished the RELEASE app's panel instead of its own.
         */
        const val PKG = BuildConfig.APPLICATION_ID
        /** No second screenshot of the front sooner than this after one. */
        const val FRONT_SHOT_GAP_MS = 1500L

        /** HyperOS's list of apps its freezer leaves alone; see [NoRestrictList]. */
        private const val NO_RESTRICT_SETTING = "MILLET_NO_RESTRICT_APP"
        /** What this build added to it, per build: the two can be installed side by side. */
        private val NO_RESTRICT_MARKER = "ai_usage_no_restrict_" + PKG.replace('.', '_')

        /** In full: `.rear.RearActivity` resolves against PKG, which is not the namespace on a debug build. */
        const val ACTIVITY = "com.newrearui.launcher.rear.RearActivity"
    }
}
