package com.newrearui.launcher.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.KeyguardManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.display.DisplayManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import android.util.Log
import android.view.Display
import com.newrearui.launcher.Panel
import com.newrearui.launcher.R
import com.newrearui.launcher.data.ConfigStore
import com.newrearui.launcher.data.PanelState
import com.newrearui.launcher.data.MaterialYouPalette
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.PanelTheme
import com.newrearui.launcher.data.StatePayload
import com.newrearui.launcher.rear.RearActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The engine maintains local panel state on a display-aware cadence and pushes
 * the encoded state to the rear panel. Also owns the respawn watchdog (Task 15 Step
 * 2b, added after the rest of this class was designed and just as load-bearing):
 * the panel keeps FLAG_KEEP_SCREEN_ON while active, including while resting in
 * always-on; only an explicit AOD sleep lets the system turn the rear display off.
 * The activity can still be killed by memory pressure, a crash, or a reboot. A dead
 * activity runs no code and cannot revive itself, so this service checks for that on
 * every tick and re-places it through the one verified path, ShizukuBridge.show().
 * See ensurePlaced() for the two guards that matter there.
 */
class RearPanelService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var displays: DisplayManager

    /** Watchdog's own memory of the last observed state, so it can tell a genuine
     *  transition from a repeated reading — see ensurePlaced(). */
    @Volatile private var watchdogState: Watchdog.State? = null
    private val superviseLock = Any()

    /** The control centre's brightness, written off the main thread, newest value only. */
    private val brightnessWorker = StoppableWorker()
    private val latestBrightness = java.util.concurrent.atomic.AtomicInteger(-1)

    /**
     * HyperOS's rear brightness and its mode, watched: automatic changes the level on its
     * own, and the control centre's cell should move when the screen does — not when it
     * next asks. A change is read through Shizuku and sent on; a burst of them while
     * automatic settles is one read, whatever arrived while it was pending.
     */
    private val brightnessPending = java.util.concurrent.atomic.AtomicBoolean(false)
    private val brightnessWatch = object : android.database.ContentObserver(
        android.os.Handler(android.os.Looper.getMainLooper()),
    ) {
        override fun onChange(selfChange: Boolean) {
            if (!brightnessPending.compareAndSet(false, true)) return
            brightnessWorker.execute {
                brightnessPending.set(false)
                sendRearBrightness()
            }
        }
    }

    /** Silent, Bluetooth, mobile data and Wi-Fi, to the panel and the shell's control centre. On brightnessWorker. */
    @Volatile private var torchOn = false
    private val torchCameraManager by lazy { getSystemService(CameraManager::class.java) }
    private val torchCameraId: String? by lazy {
        runCatching {
            val cm = torchCameraManager ?: return@runCatching null
            cm.cameraIdList.firstOrNull { id ->
                val c = cm.getCameraCharacteristics(id)
                c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                    c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        }.getOrNull()
    }
    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId != torchCameraId) return
            if (torchOn != enabled) {
                torchOn = enabled
                if (config().primaryQuickTile == PanelConfig.QUICK_TILE_TORCH) {
                    brightnessWorker.execute { sendQuickStates() }
                }
            }
        }
    }

    private fun sendQuickStates() {
        val tileMode = config().primaryQuickTile
        val firstState = when (tileMode) {
            PanelConfig.QUICK_TILE_TORCH -> torchOn
            PanelConfig.QUICK_TILE_DND -> {
                val nm = getSystemService(NotificationManager::class.java)
                (nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL) !=
                    NotificationManager.INTERRUPTION_FILTER_ALL
            }
            else -> getSystemService(android.media.AudioManager::class.java).ringerMode !=
                android.media.AudioManager.RINGER_MODE_NORMAL
        }
        val bridge = Graph.of(this).bridge
        val rest = bridge.quickStates()
        val states = booleanArrayOf(firstState, rest?.get(0) ?: false, rest?.get(1) ?: false, rest?.get(2) ?: false)
        sendBroadcast(
            Intent(RearActivity.ACTION_QUICK_STATES).setPackage(packageName)
                .putExtra(RearActivity.EXTRA_QUICK_STATES, states)
                .putExtra(RearActivity.EXTRA_QUICK_REACHABLE, rest != null),
        )
        // And to the shell, for its control centre over a guest.
        bridge.setQuickStates(states, rest != null)
    }

    /** The switches, watched as the brightness is: a change anywhere reaches the tiles at once. */
    private val quickPending = java.util.concurrent.atomic.AtomicBoolean(false)
    private val quickWatch = object : android.database.ContentObserver(
        android.os.Handler(android.os.Looper.getMainLooper()),
    ) {
        override fun onChange(selfChange: Boolean) {
            if (!quickPending.compareAndSet(false, true)) return
            brightnessWorker.execute {
                quickPending.set(false)
                sendQuickStates()
            }
        }
    }

    /** The rear brightness and whether it is automatic, to the panel. On brightnessWorker. */
    private fun sendRearBrightness() {
        val bridge = Graph.of(this).bridge
        val value = bridge.rearBrightness() ?: -1
        val auto = bridge.rearAutoBrightness() ?: false
        sendBroadcast(
            Intent(RearActivity.ACTION_REAR_BRIGHTNESS).setPackage(packageName)
                .putExtra(RearActivity.EXTRA_BRIGHTNESS, value)
                .putExtra(RearActivity.EXTRA_AUTO_BRIGHTNESS, auto),
        )
    }

    /**
     * The panel's power as this listener last saw it — see onDisplayChanged. Seeded from the
     * display itself as the listener is registered (onCreate), never assumed: see PanelPower.
     */
    private var panelPower = PanelPower(on = false)

    /** When the rear display last went dark, for telling a lock's sleep from an earlier one. */
    @Volatile private var rearWentOffAt = 0L
    @Volatile private var rearSleptAfterUnlock = false
    private var aodUnlockSleepJob: Job? = null

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}

        /**
         * Repaints the panel when it wakes. Deliberately does NOT fetch.
         *
         * This callback fires on every change to a display's properties — brightness
         * ramps, refresh-rate switches between 60 and 120Hz, rotation — not only on
         * power transitions. It previously ran a full safeTick() on each one, so an
         * ordinary brightness ramp produced a burst of requests, observed at up to
         * three per second.
         *
         * Two things fix that, and both are needed. The state check makes this act only
         * on a genuine off -> on transition instead of every property change. And a
         * wake does not need new data anyway: showing the panel what the repository
         * already holds is exactly the "no extra calls, just render what's already in"
         * rule the rest of this app follows. Fresh numbers arrive on the poll loop's
         * own schedule.
         */
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Panel.DISPLAY_ID) return
            // Pocket mode hears every change, and keeps only the power (PocketMode.lit).
            pocket?.sync()
            val change = panelPower.see(panelOn())
            if (change == PanelPower.Change.WENT_DARK) rearWentOffAt = android.os.SystemClock.elapsedRealtime()
            if (change != PanelPower.Change.WOKE) return
            rearSleptAfterUnlock = false
            stepTracker?.refreshDay()
            setDozingAsync(false)
            PanelAwake.setDozing(false)
            scope.launch(Dispatchers.IO) { safeSupervise() }
        }
    }

    private var portalApps: PortalAppsLoader? = null

    /** Pocket mode's sensor and calls — see PocketWatch for why they live in this process. */
    private var pocket: PocketWatch? = null
    /** Dual-proximity Flip-to-peek watcher (active only when AOD is off). */
    private var flipPeek: FlipToPeekWatch? = null
    private var stopConfigWatch: (() -> Unit)? = null
    private var stepTracker: PhoneStepTracker? = null

    /** Installs, updates, removals and a language change all alter the pinned apps' icons or names. */
    private val portalAppsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { portalApps?.refresh() }
    }

    private val mirrorReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            BackNotices.panelAod = intent?.getBooleanExtra(com.newrearui.launcher.rear.RearActivity.EXTRA_MIRROR_AOD, false) == true
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        // The type must be passed here as well as declared in the manifest — they are
        // two separate assertions and the framework checks both. specialUse rather than
        // dataSync: see the manifest for why the six-hour cap on dataSync would take the
        // panel down every afternoon.
        androidx.core.app.ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification(),
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
        )
        val app = Graph.of(this)
        // Step samples and slider edits also write config. Neither should enumerate installed apps.
        val loader = PortalAppsLoader(this) { app.bridge.setPortalApps(it) }.also { portalApps = it }
        var observed = config()
        stopConfigWatch = ConfigStore(this).listen {
            val before = observed
            val cfg = config()
            observed = cfg
            if (before.portalApps != cfg.portalApps || before.portalOnlySelected != cfg.portalOnlySelected) {
                loader.refresh()
            }
            if (WeatherPoll.needsRefresh(before, cfg)) WeatherPoll.nudge()
            flipPeek?.syncConfig(cfg)
            val flexChanged = before.alwaysOn != cfg.alwaysOn || before.aodFlexMode != cfg.aodFlexMode
            val scheduleChanged = before.aodScheduleEnabled != cfg.aodScheduleEnabled ||
                before.aodScheduleStartMin != cfg.aodScheduleStartMin ||
                before.aodScheduleEndMin != cfg.aodScheduleEndMin ||
                before.aodPauseOnDnd != cfg.aodPauseOnDnd ||
                before.lowBatteryAodCutoff != cfg.lowBatteryAodCutoff
            if (cfg.alwaysOn && cfg.aodFlexMode && (flexChanged || scheduleChanged)) {
                wakeFlexIfAllowed("Flex Mode (AON) enabled")
            } else if (flexChanged && before.aodFlexMode && !cfg.aodFlexMode && !screenOffOrLocked()) {
                scheduleAodSleepAfterUnlock("Flex Mode disabled")
            }
        }
        ContextCompat.registerReceiver(this, portalAppsReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this, portalAppsReceiver,
            IntentFilter(Intent.ACTION_LOCALE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        // Whether the panel is in always-on, for the notifications' banner (BackNotices.panelAod).
        ContextCompat.registerReceiver(this, mirrorReceiver,
            IntentFilter(com.newrearui.launcher.rear.RearActivity.ACTION_MIRROR), ContextCompat.RECEIVER_NOT_EXPORTED)
        loader.refresh()
        displays = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        // As the back is NOW: a back lit when this service starts is not a back waking up at
        // its first refresh-rate change (PanelPower).
        panelPower = PanelPower(on = panelOn())
        pocket = PocketWatch(this, app.bridge).also { it.setSwitch(true); it.sync() }
        flipPeek = FlipToPeekWatch(this, app.bridge).also { it.syncConfig(config()) }
        displays.registerDisplayListener(displayListener, null)
        // RECEIVER_NOT_EXPORTED is required, not optional: on API 34+ a receiver whose
        // filter contains a NON-system action must declare its export state or
        // registerReceiver throws SecurityException and takes the service down at
        // startup. ACTION_STRANDED is ours, so this filter is no longer system-only.
        // NOT_EXPORTED still receives it — RearActivity is a different process but the
        // same UID.
        runCatching {
            contentResolver.registerContentObserver(
                android.provider.Settings.System.getUriFor("sub_display_screen_brightness"), false, brightnessWatch,
            )
            contentResolver.registerContentObserver(
                android.provider.Settings.Secure.getUriFor("sub_display_screen_brightness_mode"), false, brightnessWatch,
            )
            for (key in listOf("bluetooth_on", "wifi_on", "mode_ringer", "zen_mode", "mobile_data", "mobile_data0", "mobile_data1", "mobile_data2", "mobile_data3")) {
                contentResolver.registerContentObserver(android.provider.Settings.Global.getUriFor(key), false, quickWatch)
            }
            torchCameraManager?.registerTorchCallback(torchCallback, android.os.Handler(android.os.Looper.getMainLooper()))
        }
        ContextCompat.registerReceiver(this, screenReceiver, IntentFilter().apply {
            // RearActivity shouting that it has landed on the wrong display. It cannot
            // move itself — moveRootTaskToDisplay needs shell privileges — so it tells
            // us and we go through Shizuku. Handled on the same path as the screen
            // broadcasts: ensureOnRear() first, which is the whole remedy when it works.
            addAction(RearActivity.ACTION_STRANDED)
            // The panel's camera button, pressed on the back of the phone. Same reason
            // it comes here: the Shizuku binding lives in this process and the panel's
            // does not.
            addAction(RearActivity.ACTION_OPEN_CAMERA)
            addAction(RearActivity.ACTION_REFRESH_WEATHER)
            addAction(RearActivity.ACTION_MAIN_SCREEN_SELECTED)
            addAction(ACTION_REFRESH_STEPS)
            addAction(RearActivity.ACTION_AOD_SLEEP)
            addAction(RearActivity.ACTION_WAKE_FOR_RING)
            addAction(RearActivity.ACTION_WAKE_FOR_AOD)
            addAction(RearActivity.ACTION_FLIP_PEEK_CANCELLED)
            // And its transport buttons, for the same reason again.
            addAction(RearActivity.ACTION_MEDIA_COMMAND)
            // The panel telling us it has let its display go, or taken it back.
            addAction(RearActivity.ACTION_DOZING)
            addAction(RearActivity.ACTION_PANEL_DRAWN)
            addAction(RearActivity.ACTION_SLEEP_NOW)
            // And whether its lock slider or always-on is up, for the shell's portal sheet.
            addAction(RearActivity.ACTION_GUARDED)
            addAction(RearActivity.ACTION_ASK_CODE)
            addAction(RearActivity.ACTION_CAPTURE)
            // The control centre's brightness: read it, set it — through Shizuku, here.
            addAction(RearActivity.ACTION_GET_REAR_BRIGHTNESS)
            addAction(RearActivity.ACTION_SET_REAR_BRIGHTNESS)
            addAction(RearActivity.ACTION_SET_REAR_AUTO_BRIGHTNESS)
            // And its switches: silent, Bluetooth, mobile data, Wi-Fi.
            addAction(RearActivity.ACTION_GET_QUICK)
            addAction(RearActivity.ACTION_SET_QUICK)
            // The panel's list of notifications, for the shell's over any page.
            addAction(RearActivity.ACTION_NOTICES_LIST)
            addAction(RearActivity.ACTION_PREPARE_IDLE)
            addAction(RearActivity.ACTION_OPEN_NOTICES_SLIDE)
            addAction(RearActivity.ACTION_POKE_VOLUME)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        // These are protected system broadcasts. Keep them separate from our private
        // receiver so USER_PRESENT reaches us while the front display is unlocked.
        ContextCompat.registerReceiver(this, deviceStateReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(android.app.AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction("android.media.VOLUME_CHANGED_ACTION")
        }, ContextCompat.RECEIVER_EXPORTED)
        // This process may be new while the panel is not: the bridge starts unguarded, and the
        // panel says its guard only when it changes. Asked for again now that ACTION_GUARDED
        // is heard, so a pocket-locked panel stays guarded across a restart of this process.
        // Its hold too: the panel answers with ACTION_DOZING, which is how the bridge — not
        // knowing whether the panel sleeps until it is told — comes to know (and only then
        // tells the shell; see ShizukuBridge.setDozing).
        sendBroadcast(Intent(RearActivity.ACTION_MIRROR_SYNC).setPackage(packageName))
        // Keep everything on Dispatchers.IO since supervise/place fork shell commands and sleep.
        scope.launch(Dispatchers.IO) {
            app.bridge.panelAlive()
        }

        // Held by this service rather than by NotificationRelay, even though the relay is
        // what authorises it. A listener service is started and stopped by the system on
        // its own schedule — it is rebound after a crash, and it is not running before
        // the user has granted access — whereas this service is the app's one long-lived
        // component and is already the thing that talks to the panel.
        media = MediaWatcher(this).also { it.start() }
        // Place the panel NOW, before either loop's first delay.
        //
        // This is the whole recovery story for an app that has been killed: the panel
        // dies with the app (RearActivity is ours, in our own :rear process, and
        // force-stop takes the Shizuku user service with it since Shizuku names that
        // process after our package). Nothing outside the app can bring it back, so
        // starting the app has to. Without this the poll loop waits out
        // initialDelayMs() — up to a full 5 minutes if a fetch completed recently —
        // and the watchdog waits its own 20s, so opening the app to fix a dead panel
        // left it dead for another 20s at best.
        //
        // Placement uses cached local state.
        //
        // In a new process the bridge is not bound yet and this first pass can only start
        // the bind (the panel's state is unknown, not dead); the real look is taken the
        // moment the service connects.
        app.bridge.onConnected = { scope.launch(Dispatchers.IO) { safeSupervise() } }
        scope.launch(Dispatchers.IO) { safeSupervise() }

        stepTracker = PhoneStepTracker(this) { _, _ ->
            if (!app.bridge.calibrating) {
                app.bridge.update(WeatherPoll.payload(app.repository.state.value, config()))
            }
        }.also { it.start() }

        val weather = WeatherPoll(
            fetch = { t -> app.weatherApi.current(t.latitude, t.longitude, t.label, System.currentTimeMillis()) },
            fix = deviceFix(this),
            configNow = ::config,
            onReading = {
                // Push at once so the line lands within a second of the fetch rather than
                // waiting for the watchdog tick, and persist so restarts don't restore an old city.
                val encoded = WeatherPoll.payload(app.repository.state.value, config())
                recordFetch(encoded)
                if (!app.bridge.calibrating) {
                    app.bridge.update(encoded)
                }
            },
            ipFallback = {
                app.weatherApi.ipLocation()?.let { Triple(it.latitude, it.longitude, it.label) }
            },
        )
        // Dispatchers.IO, not the scope's own Default: fetch is a blocking OkHttp
        // execute() that can sit for up to ten seconds, and Default has as many threads
        // as there are cores — the same reason PanelRepository.refresh runs under IO.

        // Supervising the display is a separate job from fetching data, on its own
        // clock. Coupling them meant a panel dismissed by MIUI's double-tap gesture
        // stayed gone until the next poll — up to five minutes of blank back screen
        // for something that should return in seconds. This loop makes no network
        // calls: it re-places using whatever the repository already holds.
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(WATCHDOG_INTERVAL_MS)
                safeSupervise()
                RelayWatch.check(this@RearPanelService)
            }
        }

        scope.launch(Dispatchers.IO) {
            cachedState()?.let { cached ->
                val restored = StatePayload.decode(cached)
                app.repository.restore(restored.state)
                WeatherPoll.remember(restored.config, restored.weather)
                val payload = WeatherPoll.payload(app.repository.state.value, config())
                if (!app.bridge.calibrating) app.bridge.update(payload)
            }
            // Restore the cache before the first live weather request can complete.
            scope.launch(Dispatchers.IO) { weather.run() }
            app.repository.onFetchCompleted = {
                recordFetch(
                    WeatherPoll.payload(app.repository.state.value, config()),
                )
            }
            delay(initialDelayMs())
            while (isActive) {
                PanelAwake.awaitAwake()
                safeTick()
                delay(Cadence.forPanelState(panelOn()))
            }
        }
    }

    /**
     * Whether the main screen is off or locked.
     *
     * No longer a reason to refuse a relaunch, and the history matters. RearActivity is
     * necessarily created on the MAIN display before being moved to the rear one, and it
     * used to carry FLAG_TURN_SCREEN_ON — so every respawn while the phone was asleep
     * woke it. Measured: mWakefulness went Dozing -> Awake on a locked relaunch. That is
     * what this guard existed to prevent, and the cost was that a panel which died while
     * the screen was off stayed dead until someone unlocked and tapped the notification.
     *
     * The flag is gone; the rear display is woken explicitly by the privileged service
     * instead, which can target one display where a window flag could not. Re-measured
     * with it removed: Dozing -> Dozing, and the panel still lands on display 1.
     *
     * Kept as a reading because it is still worth LOGGING which case a recovery happened
     * in, and because the keyguard remains the one situation where a stray placement is
     * visible rather than merely wasteful.
     */
    private fun screenOffOrLocked(): Boolean {
        val power = getSystemService(PowerManager::class.java)
        if (power != null && !power.isInteractive) return true
        return getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
    }

    private fun wakeFlexIfAllowed(reason: String) {
        aodUnlockSleepJob?.cancel()
        aodUnlockSleepJob = null
        if (panelOn()) return
        scope.launch(Dispatchers.IO) {
            val bridge = Graph.of(this@RearPanelService).bridge
            if (bridge.isPocketed() || bridge.guestOnTop() == true) return@launch
            val latest = config()
            if (!latest.aodFlexMode || !isAodAllowedNow(latest) || panelOn() || bridge.isPocketed()) return@launch
            bridge.setDozing(false)
            bridge.wake(reason)
            sendBroadcast(Intent(RearActivity.ACTION_ENTER_AOD).setPackage(packageName))
        }
    }

    private fun scheduleAodSleepAfterUnlock(source: String) {
        val cfg = config()
        if (!cfg.alwaysOn || cfg.aodFlexMode) {
            aodUnlockSleepJob?.cancel()
            aodUnlockSleepJob = null
            return
        }
        aodUnlockSleepJob?.cancel()
        Log.i(TAG, "front unlocked via $source; starting five-second AOD timeout")
        aodUnlockSleepJob = scope.launch {
            delay(AOD_SLEEP_AFTER_UNLOCK_MS)
            val nowCfg = config()
            if (!nowCfg.alwaysOn || nowCfg.aodFlexMode || screenOffOrLocked()) {
                Log.i(TAG, "AOD unlock timeout cancelled because the front locked, Flex Mode is on, or AOD was disabled")
                return@launch
            }
            Log.i(TAG, "front remains unlocked after five seconds; asking the AOD panel to sleep")
            sendBroadcast(
                Intent(RearActivity.ACTION_AOD_UNLOCK_TIMEOUT).setPackage(packageName),
            )
        }
    }

    private fun panelOn(): Boolean =
        displays.getDisplay(Panel.DISPLAY_ID)?.state == Display.STATE_ON

    /**
     * tick(), guarded so one transient failure (a flaky network refresh, a Shizuku
     * hiccup) can't silently kill the polling loop forever. Without this, an
     * uncaught exception either escapes the `while (isActive)` loop in onCreate() —
     * ending polling for the rest of the process's life — or, from the
     * DisplayListener's fire-and-forget launch, an uncaught exception on
     * Dispatchers.Default with no installed handler. Cancellation must still
     * propagate normally, so it is rethrown rather than logged.
     */
    /** Handles private requests from the rear activity that need this process's bridge. */
    private val deviceStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_DATE_CHANGED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> stepTracker?.refreshDay()
                android.app.AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED -> {
                    sendBroadcast(Intent(RearActivity.ACTION_NOTIFICATIONS_SYNC).setPackage(packageName))
                    return
                }
                Intent.ACTION_SCREEN_OFF -> {
                    aodUnlockSleepJob?.cancel()
                    aodUnlockSleepJob = null
                    lockRelightJob?.cancel()
                    val cfgAtLock = config()
                    val wantsRelight = isAodAllowedNow(cfgAtLock)
                    val flexAtLock = cfgAtLock.aodFlexMode
                    val lockedAt = android.os.SystemClock.elapsedRealtime()
                    val sleptAfterUnlock = rearSleptAfterUnlock
                    val rearOnAtLock = panelOn()
                    rearSleptAfterUnlock = false
                    lockRelightJob = scope.launch(Dispatchers.IO) {
                        if (wantsRelight) {
                            val bridge = Graph.of(this@RearPanelService).bridge
                            val dozingAtLock = bridge.dozingOrNull()
                            val guestAtLock = bridge.guestOnTop()
                            val pocketedAtLock = bridge.isPocketed()
                            delay(RELIGHT_AFTER_LOCK_MS)
                            if (!screenOffOrLocked() && !flexAtLock) return@launch
                            val together = kotlin.math.abs(rearWentOffAt - lockedAt) <= WENT_DARK_TOGETHER_MS
                            if (LockRelight.relight(
                                    together,
                                    dozingAtLock,
                                    guestAtLock,
                                    sleptAfterUnlock,
                                    rearOnAtLock,
                                    pocketedAtLock,
                                    flexMode = flexAtLock,
                                )
                            ) {
                                Log.i(TAG, "the front locked — showing always-on on the rear display")
                                if (panelOn()) {
                                    sendBroadcast(
                                        Intent(RearActivity.ACTION_ENTER_AOD).setPackage(packageName),
                                    )
                                    // HyperOS occasionally finishes sleeping group 1 slightly past 1s.
                                    delay(RELIGHT_VERIFY_DELAY_MS)
                                    val cfgNow = config()
                                    if ((screenOffOrLocked() || cfgNow.aodFlexMode) &&
                                        isAodAllowedNow(cfgNow) &&
                                        !bridge.isPocketed() &&
                                        bridge.guestOnTop() != true &&
                                        !panelOn()
                                    ) {
                                        Log.i(TAG, "HyperOS slept the rear slightly after lock — relighting into always-on")
                                        bridge.setDozing(false)
                                        bridge.wake("always-on after delayed HyperOS sleep")
                                        sendBroadcast(
                                            Intent(RearActivity.ACTION_ENTER_AOD).setPackage(packageName),
                                        )
                                    }
                                } else {
                                    bridge.setDozing(false)
                                    bridge.wake("always-on after the lock")
                                    sendBroadcast(
                                        Intent(RearActivity.ACTION_ENTER_AOD).setPackage(packageName),
                                    )
                                }
                            } else if (together) {
                                Log.i(TAG, "the front locked and took the back with it — left dark " +
                                    "(asleep on purpose: $dozingAtLock, a guest on top: $guestAtLock)")
                            }
                        }
                        safeSupervise()
                    }
                    return
                }
                Intent.ACTION_SCREEN_ON -> {
                    lockRelightJob?.cancel()
                    lockRelightJob = null
                }
                Intent.ACTION_USER_PRESENT -> {
                    lockRelightJob?.cancel()
                    lockRelightJob = null
                    val cfg = config()
                    if (cfg.alwaysOn && cfg.aodFlexMode) {
                        wakeFlexIfAllowed("Flex Mode (AON) on unlock")
                    } else {
                        scheduleAodSleepAfterUnlock("USER_PRESENT")
                    }
                }
                Intent.ACTION_POWER_CONNECTED -> {
                    scope.launch(Dispatchers.IO) {
                        if (Graph.of(this@RearPanelService).bridge.wake("the charger")) {
                            sendBroadcast(
                                Intent(RearActivity.ACTION_LOCK).setPackage(packageName),
                            )
                        }
                    }
                    return
                }
                NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> {
                    brightnessWorker.execute { sendQuickStates() }
                    return
                }
                "android.media.VOLUME_CHANGED_ACTION" -> {
                    if (intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) ==
                        android.media.AudioManager.STREAM_MUSIC
                    ) {
                        scope.launch(Dispatchers.IO) {
                            Graph.of(this@RearPanelService).bridge.pokeVolume()
                        }
                    }
                    return
                }
            }
            scope.launch(Dispatchers.IO) { safeSupervise() }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == RearActivity.ACTION_WAKE_FOR_RING) {
                rearSleptAfterUnlock = false
                runDozingIpc { bridge ->
                    bridge.setDozing(false)
                    bridge.wake("alarm or timer ringing")
                }
                return
            }
            if (intent?.action == RearActivity.ACTION_WAKE_FOR_AOD) {
                rearSleptAfterUnlock = false
                runDozingIpc { bridge ->
                    if (!bridge.isPocketed()) {
                        bridge.setDozing(false)
                        bridge.wake("active timer or alarm in AOD")
                    }
                }
                return
            }
            if (intent?.action == RearActivity.ACTION_FLIP_PEEK_CANCELLED) {
                flipPeek?.onUserUnlocked()
                return
            }
            if (intent?.action == RearActivity.ACTION_AOD_SLEEP) {
                val afterUnlock = intent.getBooleanExtra(
                    RearActivity.EXTRA_AOD_SLEEP_AFTER_UNLOCK,
                    false,
                )
                rearSleptAfterUnlock = afterUnlock
                runDozingIpc { bridge ->
                    bridge.setDozing(true)
                    if (bridge.sleepDisplay()) {
                        Log.i(TAG, if (afterUnlock) {
                            "AOD unlock timeout: rear power group slept"
                        } else {
                            "AOD double tap: rear power group slept"
                        })
                    } else {
                        rearSleptAfterUnlock = false
                        bridge.setDozing(false)
                        Log.w(TAG, if (afterUnlock) {
                            "AOD unlock timeout: rear power-group sleep was refused"
                        } else {
                            "AOD double tap: rear power-group sleep was refused"
                        })
                        sendBroadcast(
                            Intent(RearActivity.ACTION_AOD_SLEEP_FAILED).setPackage(packageName),
                        )
                    }
                }
                return
            }
            // The camera is not a placement problem, so it does not go through the
            // supervisor: that path exists to get the panel back where it belongs, and
            // running it here would have a camera tap second-guessing the panel's
            // position at the exact moment something else is about to cover it.
            if (intent?.action == RearActivity.ACTION_OPEN_CAMERA) {
                val home = intent.getParcelableExtra(RearActivity.EXTRA_CAMERA_HOME, android.graphics.Bitmap::class.java)
                scope.launch(Dispatchers.IO) { Graph.of(this@RearPanelService).bridge.openCamera(home) }
                return
            }
            if (intent?.action == RearActivity.ACTION_REFRESH_WEATHER) {
                WeatherPoll.nudge()
                return
            }
            if (intent?.action == RearActivity.ACTION_MAIN_SCREEN_SELECTED) {
                val screenId = intent.getStringExtra(RearActivity.EXTRA_MAIN_SCREEN) ?: return
                scope.launch(Dispatchers.IO) {
                    val updated = ConfigStore(this@RearPanelService).update { it.copy(activeMainScreen = screenId) }
                    val graph = Graph.of(this@RearPanelService)
                    graph.bridge.update(WeatherPoll.payload(graph.repository.state.value, updated))
                }
                return
            }
            if (intent?.action == ACTION_REFRESH_STEPS) {
                stepTracker?.refreshIfPermitted()
                return
            }
            // THE CHARGER GOING IN LIGHTS THE PANEL.
            //
            // The cell fills over five seconds and is worth seeing, and the rear display
            // dozes on its own to save battery — so without this, plugging the phone in
            // while it slept animated the whole thing onto a dark screen. The panel draws
            // it either way; this is only about there being a screen lit to draw it on.
            //
            // Waking lives HERE rather than in the panel, because the panel cannot: the
            // keyevent has to be aimed at one display and that needs the privileged
            // service, which this process holds the binding for.
            // THE PANEL IS ASLEEP ON PURPOSE — or awake again. Neither supervisor can
            // work this out for itself; see IRearService.setDozing.
            if (intent?.action == RearActivity.ACTION_GET_REAR_BRIGHTNESS) {
                brightnessWorker.execute {
                    sendRearBrightness()
                }
                return
            }
            if (intent?.action == RearActivity.ACTION_NOTICES_LIST) {
                val keys = intent.getStringArrayExtra(RearActivity.EXTRA_NOTIFICATION_KEYS).orEmpty()
                val pkgs = intent.getStringArrayExtra(RearActivity.EXTRA_NOTICES_PKGS).orEmpty()
                val apps = intent.getStringArrayExtra(RearActivity.EXTRA_NOTICES_APPS).orEmpty()
                val titles = intent.getStringArrayExtra(RearActivity.EXTRA_NOTICES_TITLES).orEmpty()
                val texts = intent.getStringArrayExtra(RearActivity.EXTRA_NOTICES_TEXTS).orEmpty()
                BackNotices.replace(this@RearPanelService, keys.indices.map { i ->
                    com.newrearui.launcher.rear.NoticeShade.Item(
                        keys[i], pkgs.getOrElse(i) { "" }, apps.getOrElse(i) { "" }, titles.getOrElse(i) { "" }, texts.getOrElse(i) { "" },
                    )
                })
                return
            }
            if (intent?.action == RearActivity.ACTION_POKE_VOLUME) {
                runDozingIpc { it.pokeVolume() }
                return
            }
            if (intent?.action == RearActivity.ACTION_PREPARE_IDLE) {
                Graph.of(this@RearPanelService).bridge.prepareIdle()
                return
            }
            if (intent?.action == RearActivity.ACTION_OPEN_NOTICES_SLIDE) {
                Graph.of(this@RearPanelService).bridge.openNoticesBySlide(
                    intent.getFloatExtra(RearActivity.EXTRA_SLIDE_DIR, -1f),
                )
                return
            }
            if (intent?.action == RearActivity.ACTION_GET_QUICK) {
                brightnessWorker.execute { sendQuickStates() }
                return
            }
            if (intent?.action == RearActivity.ACTION_SET_QUICK) {
                val which = intent.getStringExtra(RearActivity.EXTRA_QUICK).orEmpty()
                val on = intent.getBooleanExtra(RearActivity.EXTRA_QUICK_ON, false)
                brightnessWorker.execute {
                    if (which == "silent") {
                        when (config().primaryQuickTile) {
                            PanelConfig.QUICK_TILE_TORCH -> {
                                torchCameraId?.let { id ->
                                    runCatching {
                                        torchCameraManager?.setTorchMode(id, on)
                                        torchOn = on
                                    }.onFailure { Log.w(TAG, "torch: ${it.message}") }
                                }
                            }
                            PanelConfig.QUICK_TILE_DND -> {
                                val nm = getSystemService(NotificationManager::class.java)
                                if (nm?.isNotificationPolicyAccessGranted != true) {
                                    Graph.of(this@RearPanelService).bridge.setQuick("silent", on)
                                }
                                runCatching {
                                    nm?.setInterruptionFilter(
                                        if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                                        else NotificationManager.INTERRUPTION_FILTER_ALL,
                                    )
                                }.onFailure { Log.w(TAG, "dnd: ${it.message}") }
                            }
                            else -> {
                                // Ensure DND policy access is granted (via Shizuku) before setting RINGER_MODE_SILENT.
                                val nm = getSystemService(NotificationManager::class.java)
                                if (nm?.isNotificationPolicyAccessGranted != true) {
                                    Graph.of(this@RearPanelService).bridge.setQuick("silent", on)
                                }
                                val audio = getSystemService(android.media.AudioManager::class.java)
                                val target = if (on) android.media.AudioManager.RINGER_MODE_SILENT
                                else android.media.AudioManager.RINGER_MODE_NORMAL
                                runCatching {
                                    audio.ringerMode = target
                                }.onFailure { Log.w(TAG, "ringer: ${it.message}") }
                                if (on && audio.ringerMode == android.media.AudioManager.RINGER_MODE_NORMAL) {
                                    runCatching { audio.ringerMode = android.media.AudioManager.RINGER_MODE_VIBRATE }
                                }
                            }
                        }
                    } else {
                        Graph.of(this@RearPanelService).bridge.setQuick(which, on)
                    }
                    // The watchers report the change; this covers a switch with none to watch.
                    sendQuickStates()
                }
                return
            }
            if (intent?.action == RearActivity.ACTION_SET_REAR_AUTO_BRIGHTNESS) {
                val on = intent.getBooleanExtra(RearActivity.EXTRA_AUTO_BRIGHTNESS, false)
                brightnessWorker.execute {
                    Graph.of(this@RearPanelService).bridge.setRearAutoBrightness(on)
                    // The level automatic picks reaches the panel through brightnessWatch,
                    // the moment HyperOS writes it.
                    sendRearBrightness()
                }
                return
            }
            if (intent?.action == RearActivity.ACTION_SET_REAR_BRIGHTNESS) {
                // A drag sends a stream of these; only the latest is worth writing, so
                // the worker writes whatever is newest when it gets to it.
                latestBrightness.set(intent.getIntExtra(RearActivity.EXTRA_BRIGHTNESS, -1))
                brightnessWorker.execute {
                    val v = latestBrightness.getAndSet(-1)
                    if (v in 1..255) Graph.of(this@RearPanelService).bridge.setRearBrightness(v)
                }
                return
            }
            if (intent?.action == RearActivity.ACTION_CAPTURE) {
                Graph.of(this@RearPanelService).bridge.capture(intent.getBooleanExtra(RearActivity.EXTRA_RECORD, false))
                return
            }
            if (intent?.action == RearActivity.ACTION_ASK_CODE) {
                Graph.of(this@RearPanelService).bridge.askBackCode()
                return
            }
            if (intent?.action == RearActivity.ACTION_GUARDED) {
                Graph.of(this@RearPanelService).bridge.setPanelGuarded(
                    intent.getBooleanExtra(RearActivity.EXTRA_GUARDED, false),
                    intent.getBooleanExtra(RearActivity.EXTRA_CONTROL_CENTER, false),
                    intent.getBooleanExtra(RearActivity.EXTRA_PANEL_AOD, false),
                )
                return
            }
            if (intent?.action == RearActivity.ACTION_PANEL_DRAWN) {
                Graph.of(this@RearPanelService).bridge.panelDrawn()
                return
            }
            if (intent?.action == RearActivity.ACTION_DOZING) {
                val dozing = intent.getBooleanExtra(RearActivity.EXTRA_DOZING, false)
                val bridge = Graph.of(this@RearPanelService).bridge
                if (!dozing && bridge.isPocketed()) {
                    // Do not let a freshly respawned RearActivity clear pocket mode while covered.
                    sendBroadcast(
                        Intent(RearActivity.ACTION_POCKET).setPackage(packageName)
                            .putExtra(RearActivity.EXTRA_POCKETED, true)
                            .putExtra(RearActivity.EXTRA_POCKET_RESTORE, false)
                            .putExtra(RearActivity.EXTRA_POCKET_GUEST, false),
                    )
                    return
                }
                setDozingAsync(dozing)
                PanelAwake.setDozing(dozing)
                return
            }
            if (intent?.action == RearActivity.ACTION_SLEEP_NOW) {
                runDozingIpc { bridge ->
                    bridge.setDozing(true)
                    if (!bridge.sleepDisplay()) Log.w(TAG, "sleep now: rear power-group sleep was refused")
                }
                return
            }
            // A transport button on the back of the phone. Also not a placement problem,
            // and also not worth a round trip through the supervisor.
            if (intent?.action == RearActivity.ACTION_MEDIA_COMMAND) {
                media?.command(
                    intent.getStringExtra(RearActivity.EXTRA_MEDIA_COMMAND).orEmpty(),
                )
                return
            }
            scope.launch(Dispatchers.IO) { safeSupervise() }
        }
    }

    /**
     * Post-placement check. Corrects, never tears down.
     *
     * This used to call bridge.hide() when the rear panel was not lit 8s after a
     * placement, on the theory that an unlit panel meant a failed move. That theory is
     * obsolete — SurfaceFlinger now tells us directly which display is compositing the
     * activity — and the action was actively destructive: hide() FINISHES the activity,
     * so every placement armed a timer that could kill the panel, and the watchdog then
     * respawned it ~20s later. Measured on device while the app sat in the background:
     * the task was destroyed and recreated on a 28-32s cycle, which is exactly this 8s
     * teardown plus the 20s watchdog. The panel was fighting itself.
     *
     * ensureOnRear() moves a genuinely stranded task back and does nothing when the
     * answer is uncertain, so an unlit-but-fine panel now costs one dumpsys instead of
     * the panel's life.
     */
    private suspend fun verifyPlacement(app: Graph) {
        delay(VERIFY_DELAY_MS)
        if (app.bridge.ensureOnRear()) Log.w(TAG, "post-placement: was on the main display, moved back")
    }

    /** Watchdog-only pass: no fetch, just make sure the panel is still up. */
    private fun safeSupervise() {
        try {
            val app = Graph.of(this)
            synchronized(superviseLock) {
                if (app.bridge.ensureOnRear()) Log.w(TAG, "panel was on the main display — moved back")
                ensurePlaced(
                    app,
                    WeatherPoll.payload(app.repository.state.value, config()),
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "supervise failed", e)
        }
    }

    @Volatile private var lockRelightJob: Job? = null

    private val dozingWorker = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "rear-dozing-ipc").apply { isDaemon = true }
    }

    private fun runDozingIpc(block: (com.newrearui.launcher.rear.ShizukuBridge) -> Unit) {
        if (dozingWorker.isShutdown) return
        runCatching {
            dozingWorker.execute { block(Graph.of(this@RearPanelService).bridge) }
        }
    }

    private fun setDozingAsync(dozing: Boolean) {
        runDozingIpc { it.setDozing(dozing) }
    }

    private fun isAodAllowedNow(cfg: PanelConfig): Boolean {
        if (!cfg.alwaysOn) return false
        val batIntent = runCatching { registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
        val level = batIntent?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = (batIntent?.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100) ?: 100).coerceAtLeast(1)
        val pct = if (level >= 0) (level * 100) / scale else 100
        val status = batIntent?.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
            status == android.os.BatteryManager.BATTERY_STATUS_FULL
        val nm = getSystemService(NotificationManager::class.java)
        val dndActive = nm != null && nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        val cal = java.util.Calendar.getInstance()
        val minuteOfDay = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
        return com.newrearui.launcher.data.PowerSchedule.pauseReason(
            alwaysOn = cfg.alwaysOn,
            lowBatteryCutoff = cfg.lowBatteryAodCutoff,
            batteryPercent = pct,
            charging = charging,
            pauseOnDnd = cfg.aodPauseOnDnd,
            dndActive = dndActive,
            scheduleEnabled = cfg.aodScheduleEnabled,
            minuteOfDay = minuteOfDay,
            startMin = cfg.aodScheduleStartMin,
            endMin = cfg.aodScheduleEndMin,
        ) == com.newrearui.launcher.data.PowerSchedule.PauseReason.NONE
    }

    private suspend fun safeTick() {
        try {
            stepTracker?.refreshDay()
            tick()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "tick failed", e)
        }
    }

    /**
     * Wall-clock time of the last completed fetch, persisted so it survives the process
     * dying. elapsedRealtime would be wrong here: it resets on reboot, and the point is
     * to remember across restarts.
     */
    private fun lastFetchAt(): Long =
        getSharedPreferences("poll", MODE_PRIVATE).getLong("lastFetchAt", 0L)

    /**
     * Persists the fetch time AND the values themselves. Carrying only the timestamp
     * meant a restart knew not to re-fetch but had nothing to show, so the panel sat
     * empty for the remainder of the interval — blank for data we already had.
     *
     * The payload is the same one broadcast to the panel: utilisations and timestamps
     * only, never a credential. See StatePayload.
     */
    private fun recordFetch(state: String) =
        getSharedPreferences("poll", MODE_PRIVATE).edit()
            .putLong("lastFetchAt", System.currentTimeMillis())
            .putString("lastState", state)
            .apply()

    /** Records the attempt without touching the cached values. See onFetchCompleted. */
    private fun recordFetchTimeOnly() =
        getSharedPreferences("poll", MODE_PRIVATE).edit()
            .putLong("lastFetchAt", System.currentTimeMillis()).apply()

    private fun cachedState(): String? =
        getSharedPreferences("poll", MODE_PRIVATE).getString("lastState", null)

    /** Resume the local state-update cadence after a service restart. */
    private fun initialDelayMs(): Long {
        val since = System.currentTimeMillis() - lastFetchAt()
        if (since < 0) return 0L // clock moved backwards; do not stall forever
        return (Cadence.FAST_MS - since).coerceIn(0L, Cadence.FAST_MS)
    }

    /**
     * Read fresh on every send, never cached in a field. A settings edit must reach the
     * panel on the next push without this service being restarted to notice it.
     */
    private fun config(): PanelConfig {
        val loaded = ConfigStore(this).load()
        if (!loaded.theme.isMaterialYou) return loaded
        val resolved = com.newrearui.launcher.rear.RearThemeLook.resolveMaterialYou(
            this, loaded.materialYouPreset, loaded.materialYouColors,
        )
        if (loaded.materialYouPreset == MaterialYouPalette.DYNAMIC && resolved != loaded.materialYouColors) {
            return com.newrearui.launcher.rear.RearThemeLook.applyThemePreset(
                this, loaded, PanelTheme.MATERIAL_YOU, MaterialYouPalette.DYNAMIC,
            )
        }
        return loaded.copy(materialYouColors = resolved)
    }

    private suspend fun tick() {
        val app = Graph.of(this)
        app.repository.refresh()
        synchronized(superviseLock) {
            val payload = WeatherPoll.payload(app.repository.state.value, config())
            val decision = ensurePlaced(app, payload)
            // A fresh respawn already delivered `payload` via the launch intent extra
            // (RearUserService.show()'s `am start --es state ...`), and calibrate mode
            // must never be touched by this service at all — only an already-alive,
            // non-calibrating panel gets the routine push. Unknown (not bound yet) too: the
            // bridge keeps it and hands it over as the service connects.
            if (decision.state == Watchdog.State.ALIVE || decision.state == Watchdog.State.UNKNOWN) {
                app.bridge.update(payload)
            }
        }
    }

    /**
     * Re-places the panel if it has died. Always-on is a user requirement, so a
     * killed activity must not stay dead until the next manual tap.
     *
     * Goes through ShizukuBridge.show() deliberately: RearUserService.show() performs
     * launch -> poll-task-id -> move -> verify -> wake in one shell-uid process.
     * Hand-rolling that sequence over adb once stranded the activity fullscreen on
     * the MAIN display and required a force-stop to recover.
     *
     * The two guards the brief calls out both live in Watchdog.decide(), which is
     * plain Kotlin and unit tested directly (WatchdogTest):
     *  - a state TRANSITION is logged once, not every failing attempt, so a stuck
     *    "Shizuku dead" / "permission revoked" / "no rear display" condition
     *    doesn't spam the log every tick. The retry itself still happens every
     *    tick — show() is called on every DEAD reading — but only at the normal
     *    Cadence.FAST_MS/SLOW_MS pace; there is no faster inner retry loop, which
     *    is what "not a tight loop" actually requires.
     *  - CALIBRATING always wins over DEAD, so a panel that crashed mid-calibration
     *    is left dead rather than "helpfully" respawned with the normal metrics
     *    payload, which would silently exit calibrate mode and reset the view
     *    under the user's hands. See ShizukuBridge.isCalibrating()'s KDoc for the
     *    one thing this cannot see: a calibrate session started via the manual adb
     *    broadcast workaround bypasses ShizukuBridge entirely and is invisible
     *    here — that is a pre-existing gap in how calibrate mode is reached today,
     *    not something this task can close without new infrastructure.
     */
    private fun ensurePlaced(app: Graph, payload: String): Watchdog.Decision =
        synchronized(superviseLock) { ensurePlacedLocked(app, payload) }

    private fun ensurePlacedLocked(app: Graph, payload: String): Watchdog.Decision {
        val decision = Watchdog.decide(
            watchdogState,
            // Null while this process is not bound to the shell — not dead. See Watchdog.decide.
            app.bridge.panelAlive(),
            app.bridge.isCalibrating(),
            // Re-placing calls show(), and show() lights the display — so this watchdog,
            // doing exactly its job, undid every deliberate sleep. See Watchdog.decide.
            app.bridge.isDozing(),
        )
        watchdogState = decision.state
        if (decision.isNewState) {
            Log.i(TAG, when (decision.state) {
                Watchdog.State.DEAD -> "rear panel not present — re-placing"
                Watchdog.State.CALIBRATING -> "calibrate mode active — watchdog standing down"
                Watchdog.State.DOZING -> "panel asleep on purpose — watchdog standing down"
                Watchdog.State.ALIVE -> "rear panel confirmed alive"
                Watchdog.State.UNKNOWN -> "not bound to the shell yet — asking again once it connects"
            })
        }
        if (decision.shouldRespawn) {
            // NOT while the keyguard is up. Respawning means ShizukuBridge.show(), and
            // show() launches on display 0 before moving to display 1 — the rear panel
            // rejects direct launches, so there is no other route. RearActivity holds
            // FLAG_SHOW_WHEN_LOCKED and setTurnScreenOn(true), so that transient launch
            // does not pass unnoticed on a locked phone: it draws over the keyguard and
            // wakes the main screen. That is the "every time I lock the screen it gets
            // sent to the main screen" report, and the cause is this respawn, not the
            // system moving anything.
            //
            // Deferring costs a dark rear panel until the phone is unlocked, which
            // nobody is looking at anyway — the alternative is hijacking the lock
            // screen every time. USER_PRESENT drives screenReceiver, so the panel is
            // back within a moment of unlocking.
            if (screenOffOrLocked()) {
                // Recover anyway. This used to return, because the respawn woke the
                // phone; it no longer does. A panel that died while the screen was off
                // is precisely the case the user cannot fix themselves — they turn the
                // rear display on by double-tapping it and find nothing there.
                Log.i(TAG, "re-placing the panel while the screen is off")
            }
            // `payload` carries the config, so a freshly launched panel comes up with
            // the user's ring geometry already applied. This used to need a second,
            // delayed push from a separate store — the panel runs in ":rear" and could
            // not see values kept only in this process — and that delay was a visible
            // window in which every respawn showed the compiled-in defaults.
            //
            // light = false: a recovery, not a request. The back is lit afterwards only if it
            // was lit before (PlaceLight) — this runs in pockets, after every app restart.
            app.bridge.show(payload, light = false)
            scope.launch(Dispatchers.IO) { verifyPlacement(app) }
        }
        return decision
    }

    /**
     * Ongoing foreground notification with a shortcut to restore the panel.
     */
    private fun notification(): Notification {
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.createNotificationChannel(
            NotificationChannel(CHANNEL, "TergoUI", NotificationManager.IMPORTANCE_LOW))
        // Tapping the notification re-places the panel. This is the only recovery path
        // that does not require opening the app, and it exists because the panel can
        // end up in states the watchdog cannot see — a task that still exists while
        // nothing composites it will read as ALIVE forever.
        val tap = PendingIntent.getForegroundService(
            this, 0,
            Intent(this, RearPanelService::class.java).setAction(ACTION_SHOW_PANEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        // A persistent indicator that the rear panel service is running.
        val builder = Notification.Builder(this, CHANNEL)
            .setContentTitle("TergoUI")
            .setContentText("Running the rear screen")
            // Ours, not a stock system glyph — this one is permanently in the
            // status bar, so it is the app's face more than any other icon.
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(Panel.Palette.WORK)
            .setContentIntent(tap)
            .setOngoing(true)
        // The warnings' channel, and any warning still standing, from a version that had them.
        runCatching { mgr.deleteNotificationChannel("limits") }
        return builder.build()
    }

    /**
     * The app was swiped out of recents.
     *
     * A foreground service is supposed to survive this, and on stock Android it does.
     * HyperOS is more aggressive: "close all" takes the process, and with it the panel —
     * which is why the setup advice says to lock the app in recents. Asking for the
     * service back immediately is the one thing this side can do about it, and it costs
     * nothing when the system was going to keep us anyway.
     *
     * Not a substitute for the autostart permission. If MIUI has decided to kill the
     * process, this call goes with it; what it recovers is the milder case where the
     * TASK is removed but the process survives.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.i(TAG, "task removed — asking for the service back")
        runCatching { start(this) }
            .onFailure { Log.w(TAG, "task removed restart rejected: ${it.message}") }
        super.onTaskRemoved(rootIntent)
    }

    /** The active media session, or null when notification access has not been granted. */
    private var media: MediaWatcher? = null

    override fun onDestroy() {
        isRunning = false
        val app = Graph.of(this)
        app.bridge.onConnected = {}
        app.repository.onFetchCompleted = null
        stopConfigWatch?.invoke()
        stopConfigWatch = null
        runCatching { unregisterReceiver(portalAppsReceiver) }
        runCatching { unregisterReceiver(mirrorReceiver) }
        portalApps?.stop()
        displays.unregisterDisplayListener(displayListener)
        pocket?.stop()
        pocket = null
        flipPeek?.stop()
        flipPeek = null
        stepTracker?.stop()
        stepTracker = null
        media?.stop()
        media = null
        try { unregisterReceiver(deviceStateReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
        runCatching { contentResolver.unregisterContentObserver(brightnessWatch) }
        runCatching { contentResolver.unregisterContentObserver(quickWatch) }
        runCatching { torchCameraManager?.unregisterTorchCallback(torchCallback) }
        scope.cancel()
        PanelAwake.clearPending()
        dozingWorker.shutdownNow()
        brightnessWorker.close()
        super.onDestroy()
    }

    /**
     * Handles the notification tap: re-place the panel, now, from cached state.
     *
     * Deliberately a re-place rather than a nudge — this is the button you reach for
     * precisely when the panel is NOT there, so it must work from a dead panel, not
     * only from a live one. It calls show() directly instead of going through
     * ensurePlaced(), because the watchdog's Watchdog.decide() will happily answer
     * ALIVE for a task that exists but is composited nowhere, which is the exact state
     * this recovers from.
     *
     * Makes no network call. The payload is whatever the repository already holds, the
     * same rule the rest of the app follows.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_SHOW_PANEL) {
            val app = Graph.of(this)
            val payload = WeatherPoll.payload(app.repository.state.value, config())
            // Asked for by a tap, so lit (light defaults to true): unlike the watchdog's.
            scope.launch(Dispatchers.IO) { app.bridge.show(payload) }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        @Volatile var isRunning = false
        const val ACTION_REFRESH_STEPS = "com.newrearui.launcher.REFRESH_STEPS"
        /** Keep the rear AOD visible briefly after the front is unlocked, then sleep it. */
        private const val AOD_SLEEP_AFTER_UNLOCK_MS = 5_000L
        /** Let HyperOS finish sleeping the back, then relight it into always-on one second after lock. */
        private const val RELIGHT_AFTER_LOCK_MS = 1_000L
        /** Follow-up check in case HyperOS finishes sleeping group 1 slightly past RELIGHT_AFTER_LOCK_MS. */
        private const val RELIGHT_VERIFY_DELAY_MS = 650L
        /** The back counts as having gone dark with the front within this of the lock. */
        private const val WENT_DARK_TOGETHER_MS = 1_500L
        /**
         * How long to wait before checking whether a placement lit the rear panel.
         * Must exceed MIUI's own rear-display timeout (observed ~5s) so a genuine
         * success is not mistaken for a failure, while keeping a bad placement's time
         * on the user's main screen short.
         */
        private const val VERIFY_DELAY_MS = 8_000L

        /**
         * How often to check the panel is still placed. Short because the user
         * dismisses it by double-tapping the rear panel, and a status display that
         * takes minutes to come back is not one you trust to be there.
         *
         * Cheap to run: no network, just an aliveness check and, if needed, a re-place
         * using cached state.
         */
        /**
         * How long after a placement to send the tuned ring geometry. Long enough for
         * the activity to have registered its receiver, short enough that the default
         * geometry is not visible for long.
         */
        private const val GEOMETRY_PUSH_DELAY_MS = 1_500L

        private const val WATCHDOG_INTERVAL_MS = 20_000L

        /** Notification tap → re-place the panel. See onStartCommand. */
        const val ACTION_SHOW_PANEL = "com.newrearui.launcher.SHOW_PANEL"

        private const val TAG = "NewRearUiPoll"
        private const val CHANNEL = "metrics"
        private const val NOTIFICATION_ID = 1

        fun start(c: Context) = c.startForegroundService(Intent(c, RearPanelService::class.java))
        // This is Context.stopService(Intent), with no SAM/listener to unregister.
        @android.annotation.SuppressLint("ImplicitSamInstance")
        fun stop(c: Context) = c.stopService(Intent(c, RearPanelService::class.java))
    }
}
