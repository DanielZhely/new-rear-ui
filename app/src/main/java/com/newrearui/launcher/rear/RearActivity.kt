package com.newrearui.launcher.rear

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.BatteryManager
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import android.view.ViewGroup
import android.view.View
import android.view.MotionEvent
import android.view.GestureDetector
import android.graphics.Color
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.newrearui.launcher.Panel
import com.newrearui.launcher.data.PowerSchedule
import com.newrearui.launcher.data.RearTimeout
import com.newrearui.launcher.data.StatePayload
import java.util.Calendar

class RearActivity : Activity() {

    companion object {
        const val ACTION_STATE = "com.newrearui.launcher.STATE"
        const val ACTION_FACE_CHECK = "com.newrearui.launcher.FACE_CHECK"

        /** Sent when this activity finds itself on the wrong display. Handled by
         *  RearPanelService, which owns the Shizuku bridge and can move it back —
         *  this process cannot, the move needs shell privileges. */
        const val ACTION_STRANDED = "com.newrearui.launcher.STRANDED"
        const val ACTION_FINISH = "com.newrearui.launcher.FINISH"
        /**
         * From the shell service while its portal sheet is up over this panel: the sheet's
         * blocker keeps every touch from the panel, so the sleep countdown is re-armed here
         * instead. Passed on by the app (IRearEvents.onPanelPoke): this receiver takes only it.
         */
        const val ACTION_PORTAL_POKE = "com.newrearui.launcher.PORTAL_POKE"
        /**
         * From the shell, for the portal sheet's Resume — passed on by the app
         * (IRearEvents.onPanelStepBack): this task goes behind the guest on the rear, which
         * is then on top without leaving the display.
         */
        const val ACTION_PORTAL_STEP_BACK = "com.newrearui.launcher.PORTAL_STEP_BACK"
        /**
         * From the shell, passed on by the app (IRearEvents.onPanelCovered): a guest on a private
         * display is up in the shell's layers over this panel ([EXTRA_PORTAL_COVERED] true), or no
         * longer. See [setCovered].
         */
        const val ACTION_PORTAL_COVERED = "com.newrearui.launcher.PORTAL_COVERED"
        const val EXTRA_PORTAL_COVERED = "covered"

        /**
         * The panel's camera swipe was committed.
         *
         * Sent from `:rear` to the main process, which is where the Shizuku binding
         * lives — this process has none of its own and should not grow one. An ordinary
         * broadcast is enough: same package, same uid, no privilege crosses here. The
         * privileged part happens on the other side.
         */
        const val ACTION_OPEN_CAMERA = "com.newrearui.launcher.OPEN_CAMERA"
        const val EXTRA_CAMERA_HOME = "camera_home"
        const val ACTION_REFRESH_WEATHER = "com.newrearui.launcher.REFRESH_WEATHER"
        const val ACTION_MAIN_SCREEN_SELECTED = "com.newrearui.launcher.MAIN_SCREEN_SELECTED"
        const val EXTRA_MAIN_SCREEN = "main_screen"

        /** Another app's notification, on its way to the panel. */
        const val ACTION_NOTIFICATION = "com.newrearui.launcher.NOTIFICATION"
        const val EXTRA_NOTIFICATION_APP = "app"
        const val EXTRA_NOTIFICATION_PKG = "pkg"
        const val EXTRA_NOTIFICATION_TITLE = "title"
        const val EXTRA_NOTIFICATION_TEXT = "text"
        const val EXTRA_NOTIFICATION_MORE_TITLE = "moreTitle"
        const val EXTRA_NOTIFICATION_MORE_TEXT = "moreText"
        /** The front's notification key (StatusBarNotification.key), for matching the front. */
        const val EXTRA_NOTIFICATION_KEY = "key"
        /**
         * "Match the front notifications" (PanelConfig.matchFrontNotifications). To the panel:
         * one left the front ([ACTION_NOTIFICATION_REMOVED], with its key), or what is on the
         * front now ([ACTION_NOTIFICATIONS_ACTIVE], every key). To the relay: a card swiped away
         * on the back ([ACTION_DISMISS_NOTIFICATION], with its key), and a request to say what is
         * on the front ([ACTION_NOTIFICATIONS_SYNC]) — the panel's process starting, the switch
         * turned on.
         */
        const val ACTION_NOTIFICATION_REMOVED = "com.newrearui.launcher.NOTIFICATION_REMOVED"
        const val ACTION_NOTIFICATIONS_ACTIVE = "com.newrearui.launcher.NOTIFICATIONS_ACTIVE"
        /** Synced front Android/Xiaomi Clock timer overriding widget slot 0. */
        const val ACTION_EXTERNAL_TIMER = "com.newrearui.launcher.EXTERNAL_TIMER"
        const val EXTRA_TIMER_ACTIVE = "timer_active"
        const val EXTRA_TIMER_RUNNING = "timer_running"
        const val EXTRA_TIMER_RINGING = "timer_ringing"
        const val EXTRA_TIMER_END_ELAPSED = "timer_end_elapsed"
        const val EXTRA_TIMER_PAUSED_REM = "timer_paused_rem"
        const val EXTRA_TIMER_TOTAL = "timer_total"
        const val EXTRA_TIMER_LABEL = "timer_label"
        const val EXTRA_TIMER_ALERT_TITLE = "timer_alert_title"
        const val EXTRA_TIMER_PKG = "timer_pkg"
        const val ACTION_EXTERNAL_TIMER_COMMAND = "com.newrearui.launcher.EXTERNAL_TIMER_COMMAND"
        const val EXTRA_TIMER_COMMAND = "timer_command"
        const val EXTRA_TIMER_ACTION_INDEX = "timer_action_index"
        const val EXTRA_TIMER_STOP_ACTION_INDEX = "timer_stop_action_index"
        const val TIMER_CMD_PAUSE = "pause"
        const val TIMER_CMD_RESUME = "resume"
        const val TIMER_CMD_CANCEL = "cancel"
        const val TIMER_CMD_DISMISS = "dismiss"
        /** Active or upcoming Clock alarm synced to the automatic Xiaomi alarm card. */
        const val ACTION_EXTERNAL_ALARM = "com.newrearui.launcher.EXTERNAL_ALARM"
        const val EXTRA_ALARM_ACTIVE = "alarm_active"
        const val EXTRA_ALARM_RINGING = "alarm_ringing"
        const val EXTRA_ALARM_TIME_MS = "alarm_time_ms"
        const val EXTRA_ALARM_LABEL = "alarm_label"
        const val EXTRA_ALARM_ID = "alarm_id"
        const val EXTRA_ALARM_REPEAT = "alarm_repeat"
        const val EXTRA_ALARM_PKG = "alarm_pkg"
        const val EXTRA_ALARM_SNOOZE_ACT = "alarm_snooze_act"
        const val EXTRA_ALARM_DISMISS_ACT = "alarm_dismiss_act"
        const val ACTION_EXTERNAL_ALARM_COMMAND = "com.newrearui.launcher.EXTERNAL_ALARM_COMMAND"
        const val EXTRA_ALARM_COMMAND = "alarm_command"
        const val EXTRA_ALARM_ACTION_INDEX = "alarm_action_index"
        const val ALARM_CMD_SNOOZE = "snooze"
        const val ALARM_CMD_DISMISS = "dismiss"
        const val ALARM_CMD_CANCEL = "cancel"
        /** Rear Moments item (shared photo or pinned note) sent to the rear screen. */
        const val ACTION_SNAP = "com.newrearui.launcher.SNAP"
        const val EXTRA_SNAP_COLOR = "snap_color"
        const val EXTRA_SNAP_ICON_PKG = "snap_icon_pkg"
        const val EXTRA_SNAP_PHOTO = "snap_photo"
        const val EXTRA_SNAP_SHOW_NOW = "snap_show_now"
        /** Shared from the back itself (an app in App Portal): no flight on the front to wait for. */
        const val EXTRA_SNAP_SHARE_DIRECT = "snap_share_direct"
        const val EXTRA_SNAP_WAS_DARK = "snap_was_dark"
        /** With [ACTION_NOTIFICATIONS_ACTIVE]: every card goes, the old keyless ones too (the debug build's clear, for filming). */
        const val EXTRA_NOTIFICATIONS_EVERYTHING = "com.newrearui.launcher.extra.NOTIFICATIONS_EVERYTHING"
        const val EXTRA_NOTIFICATION_KEYS = "keys"
        const val ACTION_NOTICES_LIST = "com.newrearui.launcher.NOTICES_LIST"
        const val EXTRA_NOTICES_PKGS = "pkgs"
        const val EXTRA_NOTICES_APPS = "apps"
        const val EXTRA_NOTICES_TITLES = "titles"
        const val EXTRA_NOTICES_TEXTS = "texts"
        const val ACTION_DISMISS_NOTIFICATION = "com.newrearui.launcher.DISMISS_NOTIFICATION"
        const val ACTION_NOTIFICATIONS_SYNC = "com.newrearui.launcher.NOTIFICATIONS_SYNC"

        /**
         * What is playing, on its way to the panel.
         *
         * Text only. The panel is told the track, the artist and whether it is running;
         * it is never given the session, because a MediaController is bound to the
         * process that obtained it and this one has no notification access of its own.
         */
        const val ACTION_MEDIA = "com.newrearui.launcher.MEDIA"
        const val EXTRA_MEDIA_ACTIVE = "mediaActive"
        const val EXTRA_MEDIA_TITLE = "mediaTitle"
        const val EXTRA_MEDIA_ARTIST = "mediaArtist"
        const val EXTRA_MEDIA_PLAYING = "mediaPlaying"

        /** A PATH to the cover, not the cover. See MediaWatcher.writeArt for why. */
        const val EXTRA_MEDIA_ART = "mediaArt"

        /**
         * Where the track is, and how to keep counting without being told again.
         *
         * A position alone would be stale the moment it arrived — the panel redraws on
         * the frame clock and the player only speaks when something changes, so a bar
         * driven by reports would sit still for a whole track and then jump. What
         * crosses instead is a position, the clock reading it was taken at, and the
         * playback speed. Both processes read the same system elapsed-time clock, so the
         * panel can carry the count forward itself and stay exact.
         *
         * Duration is 0 or negative for anything that has no end — a live stream, a
         * radio session — and the bar is simply not drawn for those.
         */
        const val EXTRA_MEDIA_DURATION = "mediaDuration"
        const val EXTRA_MEDIA_POSITION = "mediaPosition"
        const val EXTRA_MEDIA_POSITION_AT = "mediaPositionAt"
        const val EXTRA_MEDIA_SPEED = "mediaSpeed"

        /**
         * The lyric sheet, in LRC, and the recording it belongs to.
         *
         * Two extras rather than one because they answer different questions, and the
         * second is what stops the artwork's oldest bug from happening again in a much
         * more visible place. Metadata is staged, so a broadcast during a track change can
         * carry the new title beside a sheet resolved for the old song — and words are far
         * harder to mistake for a coincidence than a sleeve is. The panel checks that the
         * sheet names the track it is about to hang it on, and shows nothing if it does not.
         *
         * The whole sheet travels, once per track, rather than a line at a time. The panel
         * already carries the position forward on its own clock, so it can pick the line
         * itself and change it exactly on the beat — where a broadcast per line would put
         * every change at the mercy of when the system felt like delivering it.
         */
        const val EXTRA_MEDIA_LYRICS = "mediaLyrics"
        const val EXTRA_MEDIA_LYRICS_FOR = "mediaLyricsFor"

        /**
         * A transport button was pressed on the panel.
         *
         * Travels the other way for the same reason ACTION_OPEN_CAMERA does: the thing
         * that can act on it lives in the main process. See MediaWatcher.command().
         */
        const val ACTION_MEDIA_COMMAND = "com.newrearui.launcher.MEDIA_COMMAND"
        const val EXTRA_MEDIA_COMMAND = "command"

        /** The commands, defined once. The panel sends these strings and
         *  MediaWatcher switches on them — two copies would be two chances to typo one. */
        const val MEDIA_PLAY_PAUSE = "playpause"
        const val MEDIA_NEXT = "next"
        const val MEDIA_PREVIOUS = "previous"

        /**
         * Seek, as `seek:<milliseconds>`.
         *
         * The one command that carries a value, and it carries it in the string rather
         * than in a second extra. The whole path — panel callback, broadcast, receiver,
         * MediaWatcher.command — is typed to a single String, and widening all of it so
         * that one command could pass a number would put an unused argument in front of
         * every other caller.
         */
        const val MEDIA_SEEK = "seek"

        /**
         * Not a transport command: the panel asking what is playing.
         *
         * :rear is destroyed and recreated constantly — every recovery, every placement,
         * every time HyperOS decides to. A broadcast is not sticky, so a panel that came
         * up after the last metadata change knew nothing about the session and showed
         * the artwork over a playing track until the next one started. It asks instead
         * of being told, because it is the one that knows when it is new.
         */
        const val MEDIA_SYNC = "sync"

        /** Show the charging cell, optionally at a stated level rather than the real one. */
        const val ACTION_CHARGE = "com.newrearui.launcher.CHARGE"
        const val EXTRA_CHARGE_PERCENT = "percent"

        /**
         * The panel lit itself, so refuse input until somebody proves they meant it.
         *
         * Sent from the main process, which is the only one that can tell. The wake goes
         * out through the privileged service and the display state is read just before
         * the keyevent lands; by the time this process hears about the notification the
         * screen is on either way and the difference has gone. See ShizukuBridge.wake.
         */
        const val ACTION_LOCK = "com.newrearui.launcher.LOCK"

        /**
         * The panel has let its display go dark on purpose, or has taken it back.
         *
         * Travels to the main process because that is where the two supervisors live, and
         * neither of them can work this out for itself: an asleep panel and a hijacked one
         * composite identically. See IRearService.setDozing.
         */
        const val ACTION_DOZING = "com.newrearui.launcher.DOZING"
        /** The panel has drawn its first frame after resuming; forwarded to the shell. */
        const val ACTION_PANEL_DRAWN = "com.newrearui.launcher.PANEL_DRAWN"
        const val ACTION_AOD_SLEEP = "com.newrearui.launcher.AOD_SLEEP"
        const val ACTION_SLEEP_NOW = "com.newrearui.launcher.SLEEP_NOW"
        const val ACTION_AOD_SLEEP_FAILED = "com.newrearui.launcher.AOD_SLEEP_FAILED"
        const val ACTION_ENTER_AOD = "com.newrearui.launcher.ENTER_AOD"
        const val ACTION_AOD_UNLOCK_TIMEOUT = "com.newrearui.launcher.AOD_UNLOCK_TIMEOUT"
        const val ACTION_WAKE_FOR_RING = "com.newrearui.launcher.WAKE_FOR_RING"
        const val ACTION_WAKE_FOR_AOD = "com.newrearui.launcher.WAKE_FOR_AOD"
        const val ACTION_FLIP_PEEK_START = "com.newrearui.launcher.FLIP_PEEK_START"
        const val ACTION_FLIP_PEEK_END = "com.newrearui.launcher.FLIP_PEEK_END"
        const val ACTION_FLIP_PEEK_CANCELLED = "com.newrearui.launcher.FLIP_PEEK_CANCELLED"
        const val EXTRA_AOD_SLEEP_AFTER_UNLOCK = "aodSleepAfterUnlock"
        /**
         * The panel's lock slider (pocket lock) or always-on came up, or went: [EXTRA_GUARDED].
         * The shell's portal sheet opens no sheet over a guarded panel. Same route as
         * [ACTION_DOZING]: the app process forwards it (IRearService.setPanelGuarded).
         */
        const val ACTION_GUARDED = "com.newrearui.launcher.GUARDED"
        /** With [ACTION_GUARDED]: the control centre is down, one of the guards. */
        const val EXTRA_CONTROL_CENTER = "controlCenter"
        const val EXTRA_PANEL_AOD = "panelAod"
        /** The shell saw a pull up from under Xiaomi's bottom window: the control centre closes. */
        const val ACTION_CLOSE_CONTROL_CENTER = "com.newrearui.launcher.CLOSE_CONTROL_CENTER"
        const val ACTION_CONTROL_CENTER_DRAG = "com.newrearui.launcher.CONTROL_CENTER_DRAG"
        const val ACTION_CONTROL_CENTER_RELEASE = "com.newrearui.launcher.CONTROL_CENTER_RELEASE"
        const val EXTRA_CC_DY = "cc_dy"
        const val EXTRA_CC_VELOCITY = "cc_velocity"
        const val EXTRA_CC_LIFTED = "cc_lifted"
        const val EXTRA_CC_OPENING = "cc_opening"
        const val ACTION_OPEN_CONTROL_CENTER = "com.newrearui.launcher.OPEN_CONTROL_CENTER"
        const val ACTION_OPEN_CONTROL_CENTER_SLIDE = "com.newrearui.launcher.OPEN_CONTROL_CENTER_SLIDE"
        const val ACTION_PREPARE_IDLE = "com.newrearui.launcher.PREPARE_IDLE"
        const val ACTION_OPEN_NOTICES_SLIDE = "com.newrearui.launcher.OPEN_NOTICES_SLIDE"
        const val EXTRA_SLIDE_DIR = "slide_dir"
        /** The back's lock came on or went ([EXTRA_BACK_LOCKED]): the shell's word (BackLock). */
        const val ACTION_BACK_LOCK = "com.newrearui.launcher.BACK_LOCK"
        const val EXTRA_BACK_LOCKED = "backLocked"
        /** The panel asks for the back's code (a held switch tapped): through the app to the shell. */
        const val ACTION_ASK_CODE = "com.newrearui.launcher.ASK_CODE"
        /** The panel's screenshot or recording tile ([EXTRA_RECORD]): through the app to the shell. */
        const val ACTION_CAPTURE = "com.newrearui.launcher.CAPTURE"
        const val EXTRA_RECORD = "record"
        /** The back's recording began or ended ([EXTRA_RECORDING]): the shell's word, for the tile. */
        const val ACTION_RECORDING = "com.newrearui.launcher.RECORDING"
        const val EXTRA_RECORDING = "recording"
        const val EXTRA_GUARDED = "guarded"
        /**
         * The control centre's brightness (ControlCenter): the panel asks for it
         * ([ACTION_GET_REAR_BRIGHTNESS]) and sets it ([ACTION_SET_REAR_BRIGHTNESS], with
         * [EXTRA_BRIGHTNESS] 1 to 255); the app process, which holds Shizuku, answers with
         * [ACTION_REAR_BRIGHTNESS] — -1 when it cannot be read.
         */
        const val ACTION_GET_REAR_BRIGHTNESS = "com.newrearui.launcher.GET_REAR_BRIGHTNESS"
        const val ACTION_SET_REAR_BRIGHTNESS = "com.newrearui.launcher.SET_REAR_BRIGHTNESS"
        const val ACTION_REAR_BRIGHTNESS = "com.newrearui.launcher.REAR_BRIGHTNESS"
        const val EXTRA_BRIGHTNESS = "brightness"
        /** Automatic rear brightness: its state in [ACTION_REAR_BRIGHTNESS], and switching it. */
        const val EXTRA_AUTO_BRIGHTNESS = "autoBrightness"
        const val ACTION_SET_REAR_AUTO_BRIGHTNESS = "com.newrearui.launcher.SET_REAR_AUTO_BRIGHTNESS"
        /**
         * The control centre's switches — silent, Bluetooth, mobile data, Wi-Fi. Asked for
         * ([ACTION_GET_QUICK]), set ([ACTION_SET_QUICK] with [EXTRA_QUICK] and [EXTRA_QUICK_ON]),
         * and told ([ACTION_QUICK_STATES]: [EXTRA_QUICK_STATES] in that order, and
         * [EXTRA_QUICK_REACHABLE], false when Shizuku cannot be reached for the last three).
         */
        const val ACTION_GET_QUICK = "com.newrearui.launcher.GET_QUICK"
        const val ACTION_SET_QUICK = "com.newrearui.launcher.SET_QUICK"
        const val ACTION_QUICK_STATES = "com.newrearui.launcher.QUICK_STATES"
        const val ACTION_POKE_VOLUME = "com.newrearui.launcher.POKE_VOLUME"
        const val EXTRA_QUICK = "quick"
        const val EXTRA_QUICK_ON = "quickOn"
        const val EXTRA_QUICK_STATES = "quickStates"
        const val EXTRA_QUICK_REACHABLE = "quickReachable"
        /** What the front screen's preview mirrors — see RearDialView.Mirror. */
        const val ACTION_MIRROR = "com.newrearui.launcher.MIRROR"
        const val ACTION_MIRROR_SYNC = "com.newrearui.launcher.MIRROR_SYNC"
        const val EXTRA_MIRROR_PAGE = "page"
        const val EXTRA_MIRROR_AOD = "aod"
        const val EXTRA_MIRROR_LOCKED = "locked"
        const val EXTRA_MIRROR_RINGS = "rings"
        const val EXTRA_MIRROR_TABLE = "table"
        const val EXTRA_MIRROR_CORNER = "corner"
        const val EXTRA_MIRROR_DIM = "dim"

        const val EXTRA_DOZING = "dozing"
        /**
         * Pocket mode, from the app process (PocketWatch): [EXTRA_POCKETED] true — the back has
         * been switched off for a pocket: let go of the display, take no hold until out of it;
         * false — out of it, and with [EXTRA_POCKET_RESTORE] being switched on again: the slider
         * up, unless [EXTRA_POCKET_GUEST] (a guest app was on top, and comes back on top).
         */
        const val ACTION_POCKET = "com.newrearui.launcher.POCKET"
        const val EXTRA_POCKETED = "pocketed"
        const val EXTRA_POCKET_RESTORE = "pocketRestore"
        const val EXTRA_POCKET_GUEST = "pocketGuest"


        const val EXTRA_STATE = "state"
        private const val TAG = "NewRearUiRear"

        /**
         * How long the activity may sit on a non-rear display before evicting itself.
         * Must comfortably exceed the launch→poll→move sequence (RearUserService.show():
         * up to 20 x 50ms of task-id polling plus the moveRootTaskToDisplay binder call),
         * while staying short enough that a user staring at a hijacked main screen is not
         * stuck for long. Never raise this to paper over a placement bug — fix the bug.
         */
        const val STRAND_GRACE_MS = 4_000L

        /**
         * How long the panel stays lit after the last thing worth looking at.
         *
         * MIUI's own rear-screen timeout is ten seconds — settings system
         * subscreen_display_time — which is right for a screen you glance at and wrong
         * for one you read. Thirty is long enough to take in three accounts and a track
         * name without reaching for it again, and short enough that a panel left face-up
         * on a desk is not costing a core.
         */
        const val AWAKE_MS = 15_000L
        /**
         * How long the rear proximity sensor has to stay covered before pocket mode switches
         * the back off (PocketWatch): a finger passing over the lens, or a hand brushing it on
         * the way to a button, is not a pocket. Three seconds, the owner's: 400 ms caught a
         * finger pulling the control centre down past the lens (2026-10-30).
         */
        const val POCKET_DEBOUNCE_MS = 3_000L
        /**
         * A cover within this of the last touch on the back is the hand using it, not a pocket
         * (PocketMode.due): the count starts over.
         */
        const val POCKET_TOUCH_QUIET_MS = 1_500L
        /** how long a notification keeps an always-on panel out of its dim, from the last card */
        const val NOTICE_GRACE_MS = 6_000L
        /** how often an always-on peek past its grace looks again for the strip to be done */
        const val PEEK_RECHECK_MS = 250L
        const val AOD_SLEEP_WAKE_GUARD_MS = 900L

        /**
         * The shortest gap between two requests to be moved back to the panel.
         *
         * A second is long against a looper and short against a person: a move that was
         * going to work has finished well inside it, and one that was not is no more
         * likely to work for being asked again immediately. See escapeAndRequestMove for
         * what the unbounded version does to system_server.
         */
        const val ESCAPE_FLOOR_MS = 1_000L

        /**
         * How long the panel waits after letting go of the display before putting itself
         * back to normal.
         *
         * Past MIUI's own power-down, which onCreate measures at about five seconds, so
         * the restore happens behind a dark screen rather than in front of somebody.
         */
        const val SLEEP_FALLBACK_MS = 30_000L
    }

    /**
     * Rear LTPO refresh-rate policy:
     * - Idle AOD / Flip-to-peek with something moving -> lowest hardware Hz (24 Hz, mode 11).
     * - Idle AOD / Flip-to-peek static (0 redraws) -> 120 Hz mode (mode 7, ddic_mode=2,
     *   ddic_min_fps=1) so the panel DDIC automatically self-refreshes down to 1 Hz.
     * - Active / touched / wake slider -> 120 Hz mode (mode 7).
     */
    private fun updateAodRefreshRate() {
        val modes = (window.decorView.display ?: display)?.supportedModes
            ?.map { AodRefreshRate.Mode(it.modeId, it.refreshRate) }
            .orEmpty()
        val idleAod = inAod && !aodSliderRevealed && !isTouchCurrentlyActive() &&
            (!::dial.isInitialized || (!dial.isLocked && !dial.aodPeek))
        val aodMoving = idleAod && ::dial.isInitialized && dial.isAodAnimating
        val chosen = AodRefreshRate.selectMode(modes, inIdleAod = idleAod, aodMoving = aodMoving)
        val attributes = window.attributes
        val targetModeId = chosen?.id ?: normalPreferredDisplayModeId
        val targetRefreshRate = chosen?.refreshRate ?: normalPreferredRefreshRate
        val stateLabel = when {
            idleAod && aodMoving -> "idle AOD moving"
            idleAod -> "idle AOD static (1 Hz LTPO)"
            else -> "active"
        }
        val modeLabel = chosen?.let { "${it.refreshRate} Hz (mode ${it.id})" }
            ?: "native default (mode $targetModeId)"
        if (attributes.preferredDisplayModeId == targetModeId &&
            attributes.preferredRefreshRate == targetRefreshRate
        ) return
        attributes.preferredDisplayModeId = targetModeId
        attributes.preferredRefreshRate = targetRefreshRate
        window.attributes = attributes
        Log.i(TAG, "display refresh mode ($stateLabel): $modeLabel")
    }

    private var localTimerRingtone: android.media.Ringtone? = null
    private var localTimerVibrator: android.os.Vibrator? = null

    private fun startLocalTimerRing() {
        if (localTimerRingtone != null) return
        runCatching {
            val uri = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM)
                ?: android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION)
            val rt = android.media.RingtoneManager.getRingtone(applicationContext, uri)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                rt.isLooping = true
            }
            rt.play()
            localTimerRingtone = rt
        }
        runCatching {
            val vib = getSystemService(android.os.Vibrator::class.java)
            if (vib != null && vib.hasVibrator()) {
                val pattern = longArrayOf(0L, 450L, 350L, 450L, 650L)
                vib.vibrate(android.os.VibrationEffect.createWaveform(pattern, 0))
                localTimerVibrator = vib
            }
        }
    }

    private fun stopLocalTimerRing() {
        runCatching { localTimerRingtone?.stop() }
        localTimerRingtone = null
        runCatching { localTimerVibrator?.cancel() }
        localTimerVibrator = null
    }

    private lateinit var dial: RearDialView
    private var cameraSwipe: CameraSwipe? = null

    /** Between onStart and onStop — stopped behind a guest, the sleep timer stands down. */
    private var started = false
    private val faceUnlock = com.newrearui.launcher.face.RearFaceUnlock(this) {
        started && !pocketed && !inAod && !calibrating && !dial.isLocked
    }

    private lateinit var calibrationView: CalibrationView
    private var calibrating = false

    /** -1 while on the rear panel; set once, to the elapsed-time clock, on the first
     *  wrong-display detection. See armEvictionTimer(). */
    private var strandedSinceMs = -1L

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            // Geometry nudges ride the same ACTION_STATE broadcast as normal status
            // updates (`--ei cx1 148 ...`, independent of the `state` payload) so a
            // human can dial the rings in live, without relaunching. Apply before
            // dispatching on action.
            when (intent?.action) {
                ACTION_FACE_CHECK -> faceUnlock.receive(intent)
                ACTION_FINISH -> finish()
                ACTION_AOD_SLEEP_FAILED -> restoreAodAfterSleepFailure()
                ACTION_ENTER_AOD -> {
                    syncPowerPolicy(forceArm = false)
                    if (aodOn && !covered && !pocketed) {
                        cancelUnlockTimeoutSleep()
                        cancelAodSleepFailure()
                        aodSleepRequested = false
                        aodSleepWentDark = false
                        aodSleepRetryCount = 0
                        enterAod(forceReassert = true)
                        if (frontLocked()) settleLockedAod()
                    }
                }
                ACTION_FLIP_PEEK_START -> startFlipPeekAod()
                ACTION_FLIP_PEEK_END -> endFlipPeekAod()
                ACTION_AOD_UNLOCK_TIMEOUT -> sleepAodAfterUnlockTimeout()
                // Firing the charging cell by hand. The real trigger is the charger
                // going in, which is awkward to arrange on demand and impossible to
                // arrange at a chosen battery level — see tools/charge.sh.
                ACTION_CHARGE -> dial.showCharging(
                    intent.getIntExtra(EXTRA_CHARGE_PERCENT, -1)
                        .let { if (it in 0..100) it else -1 },
                )
                // Also the guard said again: the app process asking may be a new one, which
                // starts unguarded (ShizukuBridge) and would otherwise never hear it — a
                // pocket-locked panel would then open the shell's sheet. Said at once from the
                // last mirror, since a dozing panel may draw no frame to publish a new one.
                // And the hold, for the same new process: it starts thinking the panel awake.
                ACTION_MIRROR_SYNC -> {
                    guardSent = null
                    dial.publishNotices()
                    lastMirror?.let { announceGuard(it.aod || it.locked || it.controlCenter, it.controlCenter, it.aod) }
                    announceHold()
                    dial.republishMirror()
                }
                // Somebody is using the portal sheet / shade over the panel: keep the screen held and re-arm timeout.
                ACTION_PORTAL_POKE -> if (!inAod && !sleepStage.dimming && !awaitingDoze && !sleptByDoubleTap) {
                    touchActive = false
                    // A clean drawer closing a guest stays over the panel: a lock raised behind the
                    // guest (a notification) may already be spent, and would put the panel out the
                    // moment it is uncovered. The drawer is being used, so clear that lock.
                    if (dial.isLocked || guardedAfterWake) {
                        window.decorView.removeCallbacks(restorePanel)
                        guardedAfterWake = false
                        unlockingBySpent = true
                        try { dial.unlock() } finally { unlockingBySpent = false }
                        dial.clearWakeBlackoutImmediately()
                        dial.sleepBackdropFade = 0f
                        sleepStage.unlocked(bySwipe = true)
                    }
                    if (!holding && display?.state == android.view.Display.STATE_ON) holdScreen(true)
                    armSleep()
                }
                ACTION_CLOSE_CONTROL_CENTER -> dial.closeControlCenter()
                ACTION_CONTROL_CENTER_DRAG -> dial.dragControlCenter(
                    intent.getFloatExtra(EXTRA_CC_DY, 0f),
                    intent.getBooleanExtra(EXTRA_CC_OPENING, false),
                )
                ACTION_CONTROL_CENTER_RELEASE -> dial.releaseControlCenter(
                    intent.getFloatExtra(EXTRA_CC_DY, 0f),
                    intent.getFloatExtra(EXTRA_CC_VELOCITY, 0f),
                    intent.getBooleanExtra(EXTRA_CC_LIFTED, true),
                    intent.getBooleanExtra(EXTRA_CC_OPENING, false),
                )
                ACTION_OPEN_CONTROL_CENTER -> dial.openControlCenter()
                ACTION_OPEN_CONTROL_CENTER_SLIDE -> dial.openControlCenterBySlide(intent.getFloatExtra(EXTRA_SLIDE_DIR, 1f))
                ACTION_BACK_LOCK -> dial.backLocked = intent.getBooleanExtra(EXTRA_BACK_LOCKED, true)
                ACTION_RECORDING -> dial.recording = intent.getBooleanExtra(EXTRA_RECORDING, false)
                // Never from a guarded panel (lock slider, pocket lock, always-on): stepping
                // back would hand the rear to the guest past the guard. No sheet opens over a
                // guarded panel, so this is only a guard come up between Resume and here.
                ACTION_PORTAL_STEP_BACK -> if (lastMirror?.let { it.locked || it.aod } == true || inAod) {
                    Log.i(TAG, "portal: step back refused — the panel is guarded")
                } else {
                    moveTaskToBack(true)
                }
                ACTION_PORTAL_COVERED -> setCovered(intent.getBooleanExtra(EXTRA_PORTAL_COVERED, false))
                ACTION_LOCK -> if (!inAod) lockPanel()
                ACTION_POCKET -> if (intent.getBooleanExtra(EXTRA_POCKETED, false)) intoPocket() else outOfPocket(
                    restore = intent.getBooleanExtra(EXTRA_POCKET_RESTORE, false),
                    guest = intent.getBooleanExtra(EXTRA_POCKET_GUEST, false),
                )
                ACTION_NOTIFICATION -> { peekForNotice(); dial.showNotification(
                    intent.getStringExtra(EXTRA_NOTIFICATION_APP).orEmpty(),
                    intent.getStringExtra(EXTRA_NOTIFICATION_PKG).orEmpty(),
                    intent.getStringExtra(EXTRA_NOTIFICATION_TITLE).orEmpty(),
                    intent.getStringExtra(EXTRA_NOTIFICATION_TEXT).orEmpty(),
                    intent.getStringExtra(EXTRA_NOTIFICATION_MORE_TITLE).orEmpty(),
                    intent.getStringExtra(EXTRA_NOTIFICATION_MORE_TEXT).orEmpty(),
                    intent.getStringExtra(EXTRA_NOTIFICATION_KEY).orEmpty(),
                ) }
                ACTION_REAR_BRIGHTNESS -> dial.rearBrightness(
                    intent.getIntExtra(EXTRA_BRIGHTNESS, -1),
                    intent.getBooleanExtra(EXTRA_AUTO_BRIGHTNESS, false),
                )
                ACTION_QUICK_STATES -> dial.quickStates(
                    intent.getBooleanArrayExtra(EXTRA_QUICK_STATES) ?: BooleanArray(4),
                    intent.getBooleanExtra(EXTRA_QUICK_REACHABLE, false),
                )
                ACTION_NOTIFICATION_REMOVED -> dial.removeNotice(intent.getStringExtra(EXTRA_NOTIFICATION_KEY).orEmpty())
                ACTION_SNAP -> {
                    dial.shareDirect = intent.getBooleanExtra(EXTRA_SNAP_SHARE_DIRECT, false)
                    dial.showSnap(
                        SnapPanel.Item(
                            key = intent.getStringExtra(EXTRA_NOTIFICATION_KEY).orEmpty(),
                            pkg = intent.getStringExtra(EXTRA_NOTIFICATION_PKG).orEmpty(),
                            app = intent.getStringExtra(EXTRA_NOTIFICATION_APP).orEmpty(),
                            text = intent.getStringExtra(EXTRA_NOTIFICATION_TEXT).orEmpty(),
                            color = intent.getIntExtra(EXTRA_SNAP_COLOR, 0),
                            photo = intent.getStringExtra(EXTRA_SNAP_PHOTO).orEmpty(),
                            iconPkg = intent.getStringExtra(EXTRA_SNAP_ICON_PKG).orEmpty(),
                            showNow = intent.getBooleanExtra(EXTRA_SNAP_SHOW_NOW, false),
                            wasDark = intent.getBooleanExtra(EXTRA_SNAP_WAS_DARK, false),
                        ),
                    )
                }
                ACTION_NOTIFICATIONS_ACTIVE -> dial.keepNotices(
                    intent.getStringArrayExtra(EXTRA_NOTIFICATION_KEYS)?.toSet() ?: emptySet(),
                    everything = intent.getBooleanExtra(EXTRA_NOTIFICATIONS_EVERYTHING, false),
                )
                ACTION_MEDIA -> dial.showMedia(
                    intent.getBooleanExtra(EXTRA_MEDIA_ACTIVE, false),
                    intent.getStringExtra(EXTRA_MEDIA_TITLE).orEmpty(),
                    intent.getStringExtra(EXTRA_MEDIA_ARTIST).orEmpty(),
                    intent.getBooleanExtra(EXTRA_MEDIA_PLAYING, false),
                    intent.getStringExtra(EXTRA_MEDIA_ART).orEmpty(),
                    intent.getLongExtra(EXTRA_MEDIA_DURATION, 0L),
                    intent.getLongExtra(EXTRA_MEDIA_POSITION, 0L),
                    intent.getLongExtra(EXTRA_MEDIA_POSITION_AT, 0L),
                    intent.getFloatExtra(EXTRA_MEDIA_SPEED, 1f),
                    intent.getStringExtra(EXTRA_MEDIA_LYRICS).orEmpty(),
                    intent.getStringExtra(EXTRA_MEDIA_LYRICS_FOR).orEmpty(),
                )
                ACTION_EXTERNAL_TIMER -> {
                    val state = ExternalClockTimer(
                        active = intent.getBooleanExtra(EXTRA_TIMER_ACTIVE, false),
                        running = intent.getBooleanExtra(EXTRA_TIMER_RUNNING, false),
                        ringing = intent.getBooleanExtra(EXTRA_TIMER_RINGING, false),
                        endElapsedMs = intent.getLongExtra(EXTRA_TIMER_END_ELAPSED, 0L),
                        pausedRemainingMs = intent.getLongExtra(EXTRA_TIMER_PAUSED_REM, 0L),
                        totalMs = intent.getLongExtra(EXTRA_TIMER_TOTAL, 0L),
                        label = intent.getStringExtra(EXTRA_TIMER_LABEL).orEmpty(),
                        alertTitle = intent.getStringExtra(EXTRA_TIMER_ALERT_TITLE).orEmpty(),
                        pkg = intent.getStringExtra(EXTRA_TIMER_PKG).orEmpty(),
                        key = intent.getStringExtra(EXTRA_NOTIFICATION_KEY).orEmpty(),
                        toggleActionIndex = intent.getIntExtra(EXTRA_TIMER_ACTION_INDEX, -1),
                        stopActionIndex = intent.getIntExtra(EXTRA_TIMER_STOP_ACTION_INDEX, -1),
                    )
                    dial.setExternalClockTimer(state)
                    if (state.active && !state.ringing) ensureActiveVisibleInAodIfAsleep()
                }
                ACTION_EXTERNAL_ALARM -> {
                    val state = ExternalClockAlarm(
                        active = intent.getBooleanExtra(EXTRA_ALARM_ACTIVE, false),
                        ringing = intent.getBooleanExtra(EXTRA_ALARM_RINGING, false),
                        triggerWallMs = intent.getLongExtra(EXTRA_ALARM_TIME_MS, 0L),
                        label = intent.getStringExtra(EXTRA_ALARM_LABEL).orEmpty(),
                        alarmId = intent.getIntExtra(EXTRA_ALARM_ID, 0),
                        isRepeat = intent.getBooleanExtra(EXTRA_ALARM_REPEAT, false),
                        pkg = intent.getStringExtra(EXTRA_ALARM_PKG).orEmpty(),
                        key = intent.getStringExtra(EXTRA_NOTIFICATION_KEY).orEmpty(),
                        snoozeActionIndex = intent.getIntExtra(EXTRA_ALARM_SNOOZE_ACT, -1),
                        dismissActionIndex = intent.getIntExtra(EXTRA_ALARM_DISMISS_ACT, -1),
                    )
                    dial.setExternalClockAlarm(state)
                    if (dial.hasActiveAlarmOrTimer() && !state.ringing) ensureActiveVisibleInAodIfAsleep()
                }
                // A geometry-only nudge (bare `--ei cx1 ...`, no `state` extra) must
                // leave the current mode untouched. Re-evaluating unconditionally with
                // `.orEmpty()` treated a missing extra the same as an explicit empty
                // payload, isCalibrate("") is false, and a nudge mid-calibration would
                // silently swap back to the ring view and drop FLAG_KEEP_SCREEN_ON —
                // panel goes dark mid-measurement. Only render on a genuine state update.
                ACTION_STATE -> if (intent.hasExtra(EXTRA_STATE)) {
                    render(intent.getStringExtra(EXTRA_STATE).orEmpty())
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overridePendingTransition(0, 0)
        // FLAG_KEEP_SCREEN_ON is applied unconditionally at the user's explicit
        // request: they want the panel present permanently, not following the
        // system timeout. Without it MIUI powers the rear display down within
        // about five seconds.
        //
        // This reverses the spec's original default and makes Task 16's pixel-drift
        // mitigation load-bearing rather than optional — a permanently-lit OLED
        // showing two fixed rings, four fixed bars and a fixed corner mark is close
        // to worst-case burn-in geometry. Do not remove the drift.
        //
        // NO turn-screen-on, and that is a fix rather than an omission. This activity is
        // necessarily created on the MAIN display before being moved to the rear one —
        // the rear display refuses a direct launch from an ordinary app, tested — so a
        // turn-screen-on flag fires on display 0 and wakes the phone. Measured: with the
        // device dozing, a relaunch took mWakefulness from Dozing to Awake. That is the
        // watchdog lighting up a phone in a pocket every time it recovers the panel, and
        // it is why recovery had to be suppressed whenever the screen was off — which in
        // turn is why the panel stayed dead until someone tapped the notification.
        //
        // The rear display is woken explicitly instead, by the privileged service, with
        // `input -d <display> keyevent WAKEUP` after every placement. That targets one
        // display; the flag could not.
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
        )
        normalPreferredDisplayModeId = window.attributes.preferredDisplayModeId
        normalPreferredRefreshRate = window.attributes.preferredRefreshRate
        setShowWhenLocked(true)
        // The display is LIVE inside the reported cutout — render across all 904px.
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        takeOverDoubleTap()

        calibrationView = CalibrationView(this)
        dial = RearDialView(this)
        // The control centre down guards it too: a swipe up from the very bottom to close it was
        // taken as the portal's pull, and opened the sheet over it (the owner, 2026-11-08).
        dial.onMirror = { m ->
            lastMirror = m
            sendMirror()
            announceGuard(m.aod || m.locked || m.controlCenter, m.controlCenter, m.aod)
        }

        dial.onWeatherRefreshTap = {
            sendBroadcast(Intent(ACTION_REFRESH_WEATHER).setPackage(packageName))
        }
        dial.onMainScreenSelected = { screenId ->
            sendBroadcast(
                Intent(ACTION_MAIN_SCREEN_SELECTED)
                    .setPackage(packageName)
                    .putExtra(EXTRA_MAIN_SCREEN, screenId),
            )
        }
        // Same shape, same reason: the session lives in the main process, so a press
        // here is a message rather than an action. The panel does NOT optimistically
        // flip its own play/pause glyph on the way out — the player answers with a real
        // state change a moment later, and guessing would show a pause button for
        // something that refused to start.
        dial.onMediaTap = { command ->
            sendBroadcast(
                Intent(ACTION_MEDIA_COMMAND)
                    .setPackage(packageName)
                    .putExtra(EXTRA_MEDIA_COMMAND, command),
            )
        }
        dial.onLockExpired = { onLockSpent() }
        // The control centre: opening asks for the brightness, the cell sets it.
        dial.onControlCenterOpening = {
            announceGuard(true, controlCenter = true, panelAod = inAod)
            sendBroadcast(Intent(ACTION_GET_REAR_BRIGHTNESS).setPackage(packageName))
            sendBroadcast(Intent(ACTION_GET_QUICK).setPackage(packageName))
        }
        dial.onControlCenterSwitchToNotices = { dir ->
            // ShellNotices' blocker takes over input above this activity, so our window may
            // never receive the matching ACTION_UP/ACTION_CANCEL for the switching swipe.
            touchActive = false
            armSleep()
            sendBroadcast(Intent(ACTION_OPEN_NOTICES_SLIDE).setPackage(packageName).putExtra(EXTRA_SLIDE_DIR, dir))
        }
        dial.onQuick = { which, on ->
            sendBroadcast(Intent(ACTION_SET_QUICK).setPackage(packageName).putExtra(EXTRA_QUICK, which).putExtra(EXTRA_QUICK_ON, on))
        }
        dial.onBrightness = { value ->
            sendBroadcast(Intent(ACTION_SET_REAR_BRIGHTNESS).setPackage(packageName).putExtra(EXTRA_BRIGHTNESS, value))
        }
        // Until the shell says, the back is as locked as the phone (BackLock): words hidden, switches held.
        dial.backLocked = runCatching { getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked }.getOrDefault(true)
        dial.onExternalTimerCommand = { timer, command ->
            val actIdx = if (command == TIMER_CMD_CANCEL || command == TIMER_CMD_DISMISS) timer.stopActionIndex else timer.toggleActionIndex
            sendBroadcast(
                Intent(ACTION_EXTERNAL_TIMER_COMMAND)
                    .setPackage(packageName)
                    .putExtra(EXTRA_TIMER_COMMAND, command)
                    .putExtra(EXTRA_TIMER_PKG, timer.pkg)
                    .putExtra(EXTRA_NOTIFICATION_KEY, timer.key)
                    .putExtra(EXTRA_TIMER_ACTION_INDEX, actIdx),
            )
        }
        dial.onLocalTimerRinging = { ringing ->
            if (ringing) startLocalTimerRing() else stopLocalTimerRing()
        }
        dial.onAodAnimatingChanged = {
            if (!isFinishing && !isDestroyed) updateAodRefreshRate()
        }
        dial.onExternalAlarmCommand = { alarm, command ->
            val actIdx = if (command == ALARM_CMD_SNOOZE) alarm.snoozeActionIndex else alarm.dismissActionIndex
            sendBroadcast(
                Intent(ACTION_EXTERNAL_ALARM_COMMAND)
                    .setPackage(packageName)
                    .putExtra(EXTRA_ALARM_COMMAND, command)
                    .putExtra(EXTRA_ALARM_PKG, alarm.pkg)
                    .putExtra(EXTRA_ALARM_ID, alarm.alarmId)
                    .putExtra(EXTRA_ALARM_REPEAT, alarm.isRepeat)
                    .putExtra(EXTRA_NOTIFICATION_KEY, alarm.key)
                    .putExtra(EXTRA_ALARM_ACTION_INDEX, actIdx),
            )
        }
        // AN ALARM OR A TIMER RINGING TAKES THE BACK: out of always-on and past the slider.
        dial.onUrgent = { wasDark ->
            Log.i(TAG, "an alarm or timer takes the back")
            window.decorView.removeCallbacks(restorePanel)
            cancelAodSleepFailure()
            awaitingDoze = false
            sleptByDoubleTap = false
            sleptDark = false
            guardedAfterWake = false
            sleepStage.unlocked(bySwipe = true)
            aodSleepRequested = false
            aodSleepWentDark = false
            if (sleepStage.dimming) endDim(off = false)
            unlockingBySpent = true
            try { exitAod(); dial.unlock() } finally { unlockingBySpent = false }
            dial.clearWakeBlackoutImmediately()
            dial.sleepBackdropFade = 0f
            dial.setRingsClosed(false, RearDialView.AOD_FADE_MS)
            holdScreen(true)
            if (wasDark || display?.state != android.view.Display.STATE_ON) {
                sendBroadcast(Intent(ACTION_WAKE_FOR_RING).setPackage(packageName))
            }
            armSleep()
        }
        // A PICTURE JUST SHARED TAKES THE BACK TOO, and keeps it no longer than anything else does:
        // out of always-on and past the slider, onto its card — and from there the back sleeps
        // by its own clock again.
        dial.onShowNow = {
            Log.i(TAG, "a shared picture takes the back")
            window.decorView.removeCallbacks(restorePanel)
            cancelAodSleepFailure()
            awaitingDoze = false
            sleptByDoubleTap = false
            sleptDark = false
            guardedAfterWake = false
            sleepStage.unlocked(bySwipe = true)
            aodSleepRequested = false
            aodSleepWentDark = false
            if (sleepStage.dimming) endDim(off = false)
            unlockingBySpent = true
            try { exitAod(); dial.unlock() } finally { unlockingBySpent = false }
            dial.clearWakeBlackoutImmediately()
            dial.sleepBackdropFade = 0f
            dial.setRingsClosed(false, RearDialView.AOD_FADE_MS)
            holdScreen(true)
            armSleep()
        }
        // Closed on the back, or looked at another way: the list keeps up (SharedPhotos).
        dial.onPhotoClosed = { key -> runCatching { SharedPhotos.remove(this, key) } }
        dial.onPhotoView = { key, view -> runCatching { SharedPhotos.setView(this, key, view) } }
        // The pictures shared before this process began: their cards, in their order.
        runCatching {
            for (p in SharedPhotos.load(this).asReversed()) {
                dial.showSnap(SnapPanel.Item(key = p.key, pkg = packageName, app = p.fromName, text = p.text, color = p.color, photo = p.path, iconPkg = p.from))
                dial.photoView(p.key, p.view)
            }
        }
        dial.onAskCode = { sendBroadcast(Intent(ACTION_ASK_CODE).setPackage(packageName)) }
        dial.onCapture = { record -> sendBroadcast(Intent(ACTION_CAPTURE).setPackage(packageName).putExtra(EXTRA_RECORD, record)) }
        dial.onAutoBrightness = { on ->
            sendBroadcast(Intent(ACTION_SET_REAR_AUTO_BRIGHTNESS).setPackage(packageName).putExtra(EXTRA_AUTO_BRIGHTNESS, on))
        }
        // The list, for the shell's over any page, now and with every change.
        dial.onNoticesChanged = { keys, pkgs, apps, titles, texts ->
            sendBroadcast(Intent(ACTION_NOTICES_LIST).setPackage(packageName)
                .putExtra(EXTRA_NOTIFICATION_KEYS, keys).putExtra(EXTRA_NOTICES_PKGS, pkgs).putExtra(EXTRA_NOTICES_APPS, apps)
                .putExtra(EXTRA_NOTICES_TITLES, titles).putExtra(EXTRA_NOTICES_TEXTS, texts))
        }
        dial.publishNotices()
        dial.onUnlocked = {
            Log.i(TAG, "unlock callback: aod=$inAod sleepRequested=$aodSleepRequested spent=$unlockingBySpent")
            guardedAfterWake = false
            if (inAod) aodSliderRevealed = false
            if (!unlockingBySpent) {
                dial.sleepBackdropFade = 0f
                dial.wakeBlackout = false
                dial.setRingsClosed(false, RearDialView.AOD_FADE_MS)
            }
            // A swipe ends the double tap's guard on later wakes; a spent lock's hand-back does not.
            sleepStage.unlocked(bySwipe = !unlockingBySpent)
            if (inAod && !unlockingBySpent) exitAod()
            // Swiped while the spent lock was letting the display go (the hand-back clears
            // awaitingDoze before it unlocks, so this is a finger): somebody is looking at
            // it — keep it, and call the hand-back off.
            if (awaitingDoze) {
                window.decorView.removeCallbacks(restorePanel)
                awaitingDoze = false
                holdScreen(true)
                armSleep()
            }
        }
        // Something worth seeing arrived. Take the display back — it may be part-way
        // through being let go after an earlier lock ran out — and call off the hand-back
        // that release queued, because the lock has just been given a fresh reason.
        dial.onNeedsScreen = {
            aodSleepRequested = false
            // Arriving during the double tap's dim it is a wake, as it would be in the dark:
            // the dim called off and the slider up (lockPanel). Left alone it was shown under
            // the veil — the hold refused while the dim runs — and went dark with the display.
            if (sleepStage.dimming) lockPanel(guardPage = true)
            window.decorView.removeCallbacks(restorePanel)
            awaitingDoze = false
            holdScreen(true)
            armSleep()
        }
        // Somebody is looking at it. Same effect, different reason — see onInteraction. And
        // a touch after the idle let go takes the hold back (TouchHold): re-arming alone left
        // the display to go dark ten seconds after the touch, on HyperOS's own timeout.
        dial.onInteraction = {
            if (TouchHold.retake(
                    holding = holding,
                    lit = display?.state == android.view.Display.STATE_ON,
                    dimming = sleepStage.dimming,
                    lettingGo = awaitingDoze,
                    sleptByDoubleTap = sleptByDoubleTap,
                    inAod = inAod,
                )
            ) holdScreen(true)
            armSleep()
        }
        setContentView(dial)
        cameraSwipe = CameraSwipe(
            home = dial,
            host = window.decorView,
            allowed = {
                panelResumed && !covered && !calibrating && !inAod && !pocketed &&
                    !aodSleepRequested && !sleepStage.dimming && dial.canSwipeToCamera()
            },
            launch = {
                cameraSwipe?.withBackground { frame ->
                    if (panelResumed && !covered && !inAod && !dial.isLocked) {
                        sendBroadcast(Intent(ACTION_OPEN_CAMERA).setPackage(packageName)
                            .putExtra(EXTRA_CAMERA_HOME, frame))
                    }
                }
            },
        )

        // No-op until we are actually on the rear panel — see hideBars().
        hideBars()

        (getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager)
            .registerDisplayListener(displayListener, null)

        ContextCompat.registerReceiver(
            this, receiver,
            IntentFilter().apply {
                addAction(ACTION_STATE); addAction(ACTION_FINISH); addAction(ACTION_NOTIFICATION)
                addAction(ACTION_FACE_CHECK)
                addAction(ACTION_MEDIA); addAction(ACTION_CHARGE); addAction(ACTION_LOCK)
                addAction(ACTION_AOD_SLEEP_FAILED)
                addAction(ACTION_ENTER_AOD)
                addAction(ACTION_FLIP_PEEK_START)
                addAction(ACTION_FLIP_PEEK_END)
                addAction(ACTION_AOD_UNLOCK_TIMEOUT)
                addAction(ACTION_MIRROR_SYNC); addAction(ACTION_PORTAL_POKE); addAction(ACTION_PORTAL_STEP_BACK); addAction(ACTION_CLOSE_CONTROL_CENTER); addAction(ACTION_CONTROL_CENTER_DRAG); addAction(ACTION_CONTROL_CENTER_RELEASE); addAction(ACTION_OPEN_CONTROL_CENTER); addAction(ACTION_OPEN_CONTROL_CENTER_SLIDE); addAction(ACTION_BACK_LOCK); addAction(ACTION_RECORDING)
                addAction(ACTION_PORTAL_COVERED)
                addAction(ACTION_NOTIFICATION_REMOVED); addAction(ACTION_NOTIFICATIONS_ACTIVE)
                addAction(ACTION_SNAP)
                addAction(ACTION_EXTERNAL_TIMER)
                addAction(ACTION_EXTERNAL_ALARM)
                addAction(ACTION_REAR_BRIGHTNESS)
                addAction(ACTION_QUICK_STATES)
                addAction(ACTION_POCKET)

            },
            // NOT EXPORTED: only this app reaches it. It was exported for the shell's own
            // `am broadcast`s (uid 2000), which let any app on the phone feed the back fake
            // metrics, fake notices or a FINISH; the shell's words now come through the app
            // (ShizukuBridge: update, hide, IRearEvents.onPanelPoke/onPanelStepBack).
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        ContextCompat.registerReceiver(
            this, systemReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(Intent.ACTION_TIME_TICK)
                addAction(android.app.AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            },
            ContextCompat.RECEIVER_EXPORTED,
        )
        refreshBatteryState(registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)))
        trustedLaunchState(intent)?.let { render(it) }
        // This process may be new, and the front may have changed while it was gone: ask
        // the relay what is there now (it answers only when matching is on).
        sendBroadcast(Intent(ACTION_NOTIFICATIONS_SYNC).setPackage(packageName))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // A singleTask panel can be handed a new intent by any app, and the launch identity
        // stays the one that created the task; state updates come through the app's own
        // receiver (ACTION_STATE, not exported) instead of this intent's extra.
    }

    /** True when [intent] was launched by the shell that places the panel or by this app itself. */
    private fun launchedTrusted(intent: Intent?): Boolean {
        if (intent == null) return false
        val uid = runCatching { launchedFromUid }.getOrDefault(-1)
        val pkg = runCatching { launchedFromPackage }.getOrNull()
        return PanelLaunch.trusted(uid, pkg, android.os.Process.myUid(), packageName)
    }

    /** The launch intent's state payload, only when the caller is trusted. */
    private fun trustedLaunchState(intent: Intent?): String? {
        if (intent == null || !intent.hasExtra(EXTRA_STATE)) return null
        if (!launchedTrusted(intent)) {
            Log.w(TAG, "ignoring panel state from an untrusted launch intent")
            return null
        }
        return intent.getStringExtra(EXTRA_STATE).orEmpty()
    }

    private fun render(payload: String) {
        val wantCalibrate = CalibrateMode.isCalibrate(payload)
        if (wantCalibrate != calibrating) {
            calibrating = wantCalibrate
            setContentView(if (calibrating) calibrationView else dial)
        }
        if (!calibrating) {
            val decoded = StatePayload.decode(payload)
            // A payload with no config (blank, "{}", a state-only stub) keeps the config in hand.
            val config = if (StatePayload.carriesConfig(payload)) decoded.config else dial.config
            val timeoutChanged = dial.config.rearTimeoutSeconds != config.rearTimeoutSeconds ||
                dial.config.lowBatteryAodCutoff != config.lowBatteryAodCutoff
            val mediaEnabled = config.showMedia &&
                (!dial.config.showMedia || (dial.config.demoMode && !config.demoMode))
            dial.config = config
            dial.state = decoded.state
            dial.weather = decoded.weather
            // A paused player may never send another update. Ask after the receiver
            // is registered and the first payload enabling media has been applied.
            if (mediaEnabled) {
                sendBroadcast(Intent(ACTION_MEDIA_COMMAND).setPackage(packageName)
                    .putExtra(EXTRA_MEDIA_COMMAND, MEDIA_SYNC))
            }
            if (config.skipWakeSlider && (dial.isLocked || guardedAfterWake || dial.wakeBlackout)) {
                guardedAfterWake = false
                sleptDark = false
                aodSliderRevealed = false
                lastLockedAodTapAt = 0L
                lastLockedAodTapRaisedSlider = false
                lockedAodTapDown = false
                sleepStage.unlocked(bySwipe = true)
                dial.clearWakeBlackoutImmediately()
                dial.setRingsClosed(false, RearDialView.AOD_FADE_MS)
                dial.sleepBackdropFade = 0f
                if (dial.isLocked) {
                    unlockingBySpent = true
                    try { dial.unlock() } finally { unlockingBySpent = false }
                }
            }
            if (config.aodFlexMode) {
                cancelUnlockTimeoutSleep()
                cancelAodSleepFailure()
                aodSleepRequested = false
                aodSleepWentDark = false
            }
            if (config.alwaysOn && flipPeekActive) {
                flipPeekActive = false
            }
            syncPowerPolicy(forceArm = timeoutChanged)
            calibrationView.geometry = PanelGeometry.of(config.effectiveRingLayout)
        }
    }

    /**
     * Arm lock mode, and hold the display up while it lasts.
     *
     * The hold matters because of what put the panel here: MIUI powers the rear display
     * down about five seconds after nothing is holding it, and the lock is armed at the
     * exact moment the display has just been woken from precisely that. Without
     * re-asserting it a lock raised by a notification could go dark before the
     * notification finished arriving.
     */
    /** Xiaomi's edge Back on the panel (RearDialView.edgeBack), plus rear hardware volume when front is locked. */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK) {
            if (event.action == android.view.KeyEvent.ACTION_UP && !event.isCanceled && ::dial.isInitialized) dial.edgeBack()
            return true
        }
        if ((event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP ||
                event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN) &&
            !inAod && frontLocked() && ::dial.isInitialized
        ) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN) {
                val dir = if (event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP) 1 else -1
                adjustRearMediaVolumeByKey(dir)
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun adjustRearMediaVolumeByKey(dir: Int) {
        val audio = getSystemService(android.media.AudioManager::class.java) ?: return
        val max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
        if (max <= 0) return
        val cur = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        val notch = (max / 15).coerceAtLeast(1)
        val next = (cur + dir * notch).coerceIn(0, max)
        if (cur == 0 && next > 0 && audio.isStreamMute(android.media.AudioManager.STREAM_MUSIC)) {
            runCatching { audio.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_UNMUTE, 0) }
        }
        if (next != cur) {
            runCatching { audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, next, 0) }
        }
        dial.invalidate()
        sendBroadcast(Intent(ACTION_POKE_VOLUME).setPackage(packageName))
    }

    private fun lockPanel(guardPage: Boolean = false) {
        // During the double tap's dim this is a wake like one in the dark: the dim is called
        // off first, or the hold below is refused (holdScreen) and the card is shown under
        // the veil, to go dark with the display a few seconds later.
        val wasDimming = sleepStage.dimming
        if (wasDimming) endDim(off = false)
        // CALL OFF ANY RESTORE ALREADY IN FLIGHT. A lock that expired a moment ago has a
        // hand-back queued for a few seconds' time, and a notification arriving inside
        // that window would otherwise be shown for a second and then have the panel
        // unlock itself underneath it — the restore firing for a lock that has since been
        // renewed.
        window.decorView.removeCallbacks(restorePanel)
        awaitingDoze = false
        holdScreen(true)
        if (dial.config.skipWakeSlider) {
            guardedAfterWake = false
            armSleep()
            return
        }
        val wakingFromDark = !takesUpdates(display?.state) || !holding || sleptDark || sleptByDoubleTap || dial.wakeBlackout
        if (guardPage || wasDimming || wakingFromDark) {
            guardedAfterWake = true
            dial.wakeBlackout = true
            dial.sleepSliderAlpha = 1f
        }
        dial.lock()
    }

    /**
     * PUT THE REAR DISPLAY OUT BY LETTING GO OF IT, not by sending it to sleep.
     *
     * A keyevent was the obvious way and it does not work: the panel holds
     * FLAG_KEEP_SCREEN_ON, so KEYCODE_SLEEP aimed at this display is granted and then
     * immediately undone by our own window. Measured — the display returned to
     * "policy=BRIGHT" before the next reading.
     *
     * Releasing the flag needs no privilege and no service, and the mechanism is already
     * documented in onCreate: without it MIUI powers this display down within about five
     * seconds. The thing that was fighting the sleep is the thing that performs it.
     *
     * The flag is NOT re-asserted on a timer. It goes back on when the display is next
     * genuinely lit — see the display listener — because re-adding it while the display
     * is dark is a request for it to be on, which is the opposite of what was asked for.
     */
    /**
     * THE DOUBLE TAP, done the way Xiaomi's own rear screen does it.
     *
     * By default HyperOS itself handles a double tap on the rear display and switches it
     * off on the spot — before the panel hears anything, which is why it went straight to
     * black. The official app opts its window out of that gesture with a MIUI window flag
     * (read by name at runtime, as the official app does — it is not in the public SDK)
     * and handles the double tap itself: dim first, off after a few seconds, a touch in
     * between calling it off. So does the panel now.
     *
     * If the flag cannot be set — another ROM, a renamed field — the system keeps the
     * gesture and the dim simply never gets a chance; nothing else changes.
     */
    private val sleepStage = DoubleTapSleep()
    private var veil: View? = null
    private var dimAnimator: ValueAnimator? = null
    /**
     * Put to sleep by the double tap, and not yet woken by anything real. While this is
     * set, requests to hold the screen are refused: the display group is still awake after
     * our power-off, so a hold alone would light the display straight back up — which a
     * media update did within 50 ms of the first successful dim. A real wake (the
     * system's double-tap-to-wake, a notification's wake, the charger) lights the display,
     * onDisplayState(true) clears this, and holds work again.
     */
    private var sleptByDoubleTap = false
    private var sleptDark = false
    private var systemDoubleTapTakenOver = false

    private val doubleTaps by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (aodActiveOrPeek && inAod) {
                    if (dial.isLocked && dial.lockBand().contains(e.x, e.y)) return false
                    aodDoubleTapConsumed = true
                    window.decorView.removeCallbacks(directAodWake)
                    directAodWakeAt = 0L
                    if (dial.isLocked) {
                        if (aodSliderRevealed) returnToIdleAod() else {
                            dial.revealAodLock()
                            setAodSliderShown(true)
                        }
                    } else if (dial.config.skipWakeSlider) {
                        aodDoubleTapConsumed = true
                        exitAod()
                    } else {
                        dial.lock()
                        setAodSliderShown(true)
                        updateAodRefreshRate()
                        aodDoubleTapConsumed = true
                    }
                    return true
                }
                // Two quick presses of a button — media, camera, close — or anywhere in the
                // open control centre, are the controls', not a sleep: the first of them has
                // already pressed what it landed on (RearDialView.onTapTarget).
                if (dial.onTapTarget(e.x, e.y) || dial.controlCenterUp) return false
                // On a picture in Rear Moments they look closer, or back out.
                if (dial.snapDoubleTap(e.x, e.y)) return false
                if (aodOn) {
                    enterAod()
                    aodDoubleTapConsumed = true
                    return true
                }
                // a second double tap during the dim calls it off; a single touch does not,
                // so a dimming panel is not brought back by a brush of the finger
                if (sleepStage.dimming) endDim(off = false) else beginDim()
                return false // observed, never consumed: the panel's own controls still get the tap
            }
        })
    }

    private var touchActive = false
    private var lastTouchEventAtMs = 0L

    private fun isTouchCurrentlyActive(): Boolean {
        if (!touchActive) return false
        if (SystemClock.uptimeMillis() - lastTouchEventAtMs > 12_000L) {
            touchActive = false
            return false
        }
        return true
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // Covered, a finger on the lens strip (the one part of the rear a private display's layer
        // leaves touches through to) is no finger on a page nobody can see: no paging, no double
        // tap's dim. A gesture is decided as it lands, and goes on as it began.
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) touchCovered = covered
        if (touchCovered) return true
        lastTouchEventAtMs = SystemClock.uptimeMillis()
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchActive = true
                if (inAod) updateAodRefreshRate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touchActive = false
        }
        if (!inAod && !sleepStage.dimming && !aodSleepRequested) {
            if (TouchHold.retake(
                    holding = holding,
                    lit = display?.state == android.view.Display.STATE_ON,
                    dimming = sleepStage.dimming,
                    lettingGo = awaitingDoze,
                    sleptByDoubleTap = sleptByDoubleTap,
                    inAod = inAod,
                )
            ) holdScreen(true)
            armSleep()
        }
        dial.toPanel(ev) // real pixels into panel units — the Pro Max's display is larger
        if (aodActiveOrPeek && inAod && dial.isLocked && !aodSleepRequested) {
            val onSliderBand = ev.actionMasked == MotionEvent.ACTION_DOWN && aodSliderRevealed && dial.lockBand().contains(ev.x, ev.y)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> if (onSliderBand) {
                    lastLockedAodTapAt = 0L
                    lastLockedAodTapRaisedSlider = false
                    lockedAodTapDown = false
                } else {
                    val isSecondTap = lastLockedAodTapAt != 0L &&
                        ev.eventTime - lastLockedAodTapAt <= android.view.ViewConfiguration.getDoubleTapTimeout() &&
                        kotlin.math.hypot(
                            (ev.x - lastLockedAodTapX).toDouble(),
                            (ev.y - lastLockedAodTapY).toDouble(),
                        ) <= 64.0
                    lastLockedAodTapAt = 0L
                    lastLockedAodTapRaisedSlider = false
                    lockedAodTapDown = !isSecondTap
                    lockedAodTapMoved = false
                    lastLockedAodTapX = ev.x
                    lastLockedAodTapY = ev.y
                    if (isSecondTap) {
                        if (!aodSliderRevealed) {
                            dial.revealAodLock()
                            setAodSliderShown(true)
                            updateAodRefreshRate()
                            Log.i(TAG, "always-on: double tap revealed the wake slider")
                            aodDoubleTapConsumed = true
                        } else {
                            returnToIdleAod()
                            aodDoubleTapConsumed = true
                        }
                        return true
                    }
                }
                MotionEvent.ACTION_MOVE -> if (
                    lockedAodTapDown &&
                    maxOf(kotlin.math.abs(ev.x - lastLockedAodTapX), kotlin.math.abs(ev.y - lastLockedAodTapY)) > 24f
                ) lockedAodTapMoved = true
                MotionEvent.ACTION_UP -> {
                    if (lockedAodTapDown && !lockedAodTapMoved) {
                        lastLockedAodTapAt = ev.eventTime
                        lastLockedAodTapX = ev.x
                        lastLockedAodTapY = ev.y
                        lastLockedAodTapRaisedSlider = false
                    }
                    lockedAodTapDown = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    lockedAodTapDown = false
                    lastLockedAodTapAt = 0L
                    lastLockedAodTapRaisedSlider = false
                }
            }
        }
        if (aodSleepRequested) {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                if (!aodSleepWentDark || SystemClock.uptimeMillis() - aodSleepRequestedAt < AOD_SLEEP_WAKE_GUARD_MS) {
                    Log.i(TAG, "always-on: consumed touch during the sleep transition")
                    return true
                }
                wakeAodAfterSleep()
                return true
            } else {
                return true
            }
        }
        if (systemDoubleTapTakenOver) doubleTaps.onTouchEvent(ev)
        if (aodSleepRequested) return true
        if (aodDoubleTapConsumed) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                aodDoubleTapConsumed = false
            }
            return true
        }
        // A dimmed page — the double tap's dim, or always-on — takes no touch but the
        // double tap: no paging, no buttons, no drag. The one exception is the slider,
        // which has to be swiped: a touch that starts on its band goes through, and so
        // does the rest of that same gesture wherever the finger wanders.
        if (sleepStage.dimming) return true
        if (inAod || guardedAfterWake) {
            if (inAod && !dial.isLocked) {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        sliderTouch = false
                        val isSecondTap = lastIdleAodTapAt != 0L &&
                            ev.eventTime - lastIdleAodTapAt <= android.view.ViewConfiguration.getDoubleTapTimeout() &&
                            kotlin.math.hypot(
                                (ev.x - lastIdleAodTapX).toDouble(),
                                (ev.y - lastIdleAodTapY).toDouble(),
                            ) <= 64.0
                        if (isSecondTap) {
                            lastIdleAodTapAt = 0L
                            aodTapDown = false
                            aodDoubleTapConsumed = true
                            if (dial.config.skipWakeSlider) {
                                window.decorView.removeCallbacks(directAodWake)
                                directAodWakeAt = 0L
                                exitAod()
                            } else {
                                dial.lock()
                                setAodSliderShown(true)
                                updateAodRefreshRate()
                                Log.i(TAG, "always-on: double tap revealed the wake slider")
                            }
                        } else {
                            aodTapDown = true
                            aodTapX = ev.x
                            aodTapY = ev.y
                            aodTapAt = ev.eventTime
                        }
                    }
                    MotionEvent.ACTION_POINTER_DOWN -> {
                        aodTapDown = false
                        lastIdleAodTapAt = 0L
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (aodTapDown && maxOf(kotlin.math.abs(ev.x - aodTapX), kotlin.math.abs(ev.y - aodTapY)) > 24f) {
                            aodTapDown = false
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        val tapped = aodTapDown && ev.eventTime - aodTapAt < 500L
                        aodTapDown = false
                        if (tapped) {
                            lastIdleAodTapAt = ev.eventTime
                            lastIdleAodTapX = aodTapX
                            lastIdleAodTapY = aodTapY
                        }
                    }
                    MotionEvent.ACTION_CANCEL -> aodTapDown = false
                }
                return true
            }
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    aodTapDown = false
                    sliderTouch = dial.isLocked && dial.lockBand().contains(ev.x, ev.y)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { val pass = sliderTouch; sliderTouch = false; return if (pass) super.dispatchTouchEvent(ev) else true }
            }
            if (!sliderTouch) return true
        }
        if (cameraSwipe?.touch(ev) == true) return true
        return super.dispatchTouchEvent(ev) || cameraSwipe?.pending == true
    }

    private fun returnToIdleAod() {
        if (!aodActiveOrPeek || !inAod) return
        aodDoubleTapConsumed = true
        window.decorView.removeCallbacks(directAodWake)
        directAodWakeAt = 0L
        lastIdleAodTapAt = 0L
        lastLockedAodTapAt = 0L
        lastLockedAodTapRaisedSlider = false
        lockedAodTapDown = false
        aodSliderRevealed = false
        if (dial.isLocked) {
            unlockingBySpent = true
            try { dial.unlock() } finally { unlockingBySpent = false }
        } else {
            dial.aodSliderShown = false
        }
        holdScreen(true)
        updateAodRefreshRate()
        Log.i(TAG, "always-on: double tap hid the wake slider; remaining in idle AOD")
    }

    private fun ensureActiveVisibleInAodIfAsleep() {
        if (!aodOn || pocketed || covered || !dial.hasActiveAlarmOrTimer()) return
        val needsWake = aodSleepRequested || !takesUpdates(display?.state) || !holding
        if (!inAod && (needsWake || sleepStage.dimming)) {
            enterAod()
        }
        if (needsWake) {
            cancelAodSleepFailure()
            aodSleepRequested = false
            aodSleepWentDark = false
            sendBroadcast(Intent(ACTION_WAKE_FOR_AOD).setPackage(packageName))
        } else {
            dial.invalidate()
        }
    }

    private fun sleepAodAfterUnlockTimeout() {
        if (!aodOn || !inAod || flipPeekActive || dial.config.aodFlexMode || frontLocked() ||
            aodSliderRevealed || dial.isLocked || isTouchCurrentlyActive() ||
            dial.aodPeek || !dial.noticesIdle || dial.hasActiveAlarmOrTimer()
        ) return
        requestAodSleep()
    }

    private var aodSleepRetryCount = 0
    private var aodSleepFailureDueAt = 0L
    private var unlockTimeoutDueAt = 0L
    private val aodSleepFailureTimeout = Runnable {
        aodSleepFailureDueAt = 0L
        restoreAodAfterSleepFailure()
    }
    private val unlockTimeoutSleep = Runnable {
        unlockTimeoutDueAt = 0L
        sleepAodAfterUnlockTimeout()
    }

    private fun cancelAodSleepFailure() {
        aodSleepFailureDueAt = 0L
        window.decorView.removeCallbacks(aodSleepFailureTimeout)
    }

    private fun scheduleAodSleepFailure(delayMs: Long) {
        aodSleepFailureDueAt = SystemClock.uptimeMillis() + delayMs
        window.decorView.removeCallbacks(aodSleepFailureTimeout)
        window.decorView.postDelayed(aodSleepFailureTimeout, delayMs)
    }

    private fun cancelUnlockTimeoutSleep() {
        unlockTimeoutDueAt = 0L
        window.decorView.removeCallbacks(unlockTimeoutSleep)
    }

    private fun scheduleUnlockTimeoutSleep(delayMs: Long) {
        unlockTimeoutDueAt = SystemClock.uptimeMillis() + delayMs
        window.decorView.removeCallbacks(unlockTimeoutSleep)
        window.decorView.postDelayed(unlockTimeoutSleep, delayMs)
    }

    private fun requestAodSleep() {
        window.decorView.removeCallbacks(directAodWake)
        cancelAodSleepFailure()
        cancelUnlockTimeoutSleep()
        directAodWakeAt = 0L
        aodSleepRetryCount = 0
        aodSleepRequested = true
        aodSleepWentDark = false
        aodSleepRequestedAt = SystemClock.uptimeMillis()
        lastIdleAodTapAt = 0L
        lastLockedAodTapAt = 0L
        lastLockedAodTapRaisedSlider = false
        lockedAodTapDown = false
        unlockingBySpent = true
        try { dial.unlock() } finally { unlockingBySpent = false }
        setAodSliderShown(false)
        cancelSleepTimers()
        holdScreen(false)
        sendBroadcast(
            Intent(ACTION_AOD_SLEEP).setPackage(packageName)
                .putExtra(EXTRA_AOD_SLEEP_AFTER_UNLOCK, true),
        )
        scheduleAodSleepFailure(2_000L)
        Log.i(TAG, "always-on: five-second front-unlock grace ended; requested rear display sleep")
    }

    private fun wakeAodAfterSleep() {
        cancelAodSleepFailure()
        cancelUnlockTimeoutSleep()
        aodSleepRequested = false
        aodSleepWentDark = false
        aodSleepRetryCount = 0
        if (aodOn && inAod) {
            if (frontLocked()) {
                settleLockedAod()
            } else if (dial.config.aodFlexMode) {
                setAodSliderShown(false)
                updateAodRefreshRate()
            } else if (dial.config.skipWakeSlider) {
                exitAod()
            } else {
                setAodSliderShown(false)
                updateAodRefreshRate()
            }
        }
        holdScreen(true)
        armSleep()
        if (inAod && !flipPeekActive && !dial.config.aodFlexMode && !dial.config.skipWakeSlider &&
            !frontLocked() && !dial.hasActiveAlarmOrTimer()
        ) {
            scheduleUnlockTimeoutSleep(5_000L)
        }
        Log.i(TAG, "always-on: woke from rear sleep with the AOD wake state restored")
    }

    private fun restoreAodAfterSleepFailure() {
        cancelAodSleepFailure()
        if (!aodSleepRequested) return
        aodSleepRequested = false
        aodSleepWentDark = false
        aodSleepRetryCount = 0
        if (aodOn && inAod && !dial.config.skipWakeSlider && !frontLocked()) {
            setAodSliderShown(false)
            updateAodRefreshRate()
        }
        holdScreen(true)
        armSleep()
        Log.w(TAG, "always-on: rear power-group sleep failed; restored the AOD wake state")
    }

    private fun retryAodSleep() {
        if (++aodSleepRetryCount > 2) {
            restoreAodAfterSleepFailure()
            return
        }
        aodSleepRequestedAt = SystemClock.uptimeMillis()
        scheduleAodSleepFailure(2_000L)
        sendBroadcast(
            Intent(ACTION_AOD_SLEEP).setPackage(packageName)
                .putExtra(EXTRA_AOD_SLEEP_AFTER_UNLOCK, true),
        )
    }

    private fun takeOverDoubleTap() {
        // The flag and MIUI's extraFlags are hidden members: filtered from ordinary
        // reflection since Android 9, visible to the official app only because it is a
        // system app. HiddenApiBypass lifts the filter for this process. (Its 4.3 crashed
        // natively on this Android release; 6.x is the one built for it.)
        runCatching { org.lsposed.hiddenapibypass.HiddenApiBypass.addHiddenApiExemptions("") }
            .onFailure { Log.w(TAG, "hidden-api exemption failed: ${it.message}") }
        val lp = WindowManager.LayoutParams::class.java
        val statics = runCatching { org.lsposed.hiddenapibypass.HiddenApiBypass.getStaticFields(lp).filterIsInstance<java.lang.reflect.Field>() }.getOrDefault(emptyList())
        val related = statics.filter { it.name.contains("SUBSCREEN") || it.name.contains("DOUBLE_TAP") }.map { it.name }
        Log.i(TAG, "double tap: hidden statics on LayoutParams about it: $related")
        val flag = statics.firstOrNull { it.name == "MIUI_FLAG_DISABLE_SUBSCREEN_DOUBLE_TAP" }
            ?.let { f -> runCatching { f.isAccessible = true; f.getInt(null) }.getOrNull() }
        if (flag == null) {
            Log.i(TAG, "no MIUI_FLAG_DISABLE_SUBSCREEN_DOUBLE_TAP on this ROM — the system keeps the double tap")
            return
        }
        // What the gesture actually consults is the window's MIUI *input* flags
        // (WindowState.getInputMiuiFlags() & 0x100 in MiuiSubscreenDoubleTapGesture), and
        // the official app reads and writes those through a hidden `miuiFlags` field on
        // the layout params. setExtraFlags, the other MIUI channel, did not reach it.
        val attrs = window.attributes
        val fields = runCatching { org.lsposed.hiddenapibypass.HiddenApiBypass.getInstanceFields(lp).filterIsInstance<java.lang.reflect.Field>() }.getOrDefault(emptyList())
        Log.i(TAG, "double tap: hidden flag fields on LayoutParams: ${fields.map { it.name }.filter { it.contains("lag") }}")
        val viaMiuiFlags = fields.firstOrNull { it.name == "miuiFlags" }?.let { f ->
            runCatching {
                f.isAccessible = true
                f.setInt(attrs, f.getInt(attrs) or flag)
                window.attributes = attrs
                true
            }.onFailure { Log.w(TAG, "miuiFlags failed: ${it.message}") }.getOrDefault(false)
        } ?: false
        val viaMethod = runCatching {
            org.lsposed.hiddenapibypass.HiddenApiBypass.invoke(android.view.Window::class.java, window, "setExtraFlags", flag, flag)
            true
        }.getOrDefault(false)
        systemDoubleTapTakenOver = viaMiuiFlags || viaMethod
        Log.i(TAG, "double tap: flag=0x${flag.toString(16)} miuiFlags=${viaMiuiFlags} setExtraFlags=${viaMethod}")
    }

    // ---- covered: a guest on a private display up in the shell's layers over this panel ----
    /**
     * Under a guest on the rear itself this activity is stopped, and all of its keeping awake
     * stands down with that (see sleepPanel). A guest on a private display leaves it RESUMED and
     * visible to the window manager, only behind the shell's opaque layers, which nothing here can
     * see. Left to itself it went on drawing to nobody (about a core, with media), its
     * FLAG_KEEP_SCREEN_ON held the back lit for as long as always-on or keep-awake ask, and thirty
     * seconds on its sleep timer said the panel was dozing, which is the shell's word to let go of
     * the back and shut its sheet, under somebody using the app.
     *
     * So covered it behaves as if stopped: no flag, no timer, no drawing but the heartbeat, no
     * touches, and it never says it dozes (the guest hold, GuestHold, has the back meanwhile).
     * [holding] goes on meaning what it means, so that it all comes back as it was when uncovered.
     * Told by the shell through the app, at every change and whenever a new panel says its hold.
     */
    private var covered = false
    private var touchCovered = false

    private fun setCovered(on: Boolean) {
        if (covered == on) return
        if (on) cameraSwipe?.clear()
        covered = on
        Log.i(TAG, if (on) "portal: covered by a private display's guest — standing down" else "portal: uncovered")
        if (on) {
            if (sleepStage.dimming) endDim(off = false)
            cancelSleepTimers()
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            // Covered panels must report non-dozing while keeping real [holding] state intact.
            sendBroadcast(Intent(ACTION_DOZING).setPackage(packageName).putExtra(EXTRA_DOZING, false))
        } else {
            // A wake lock raised behind a guest can run out while the panel is covered; uncovering
            // must show the panel, not put it straight to sleep on its first frame.
            if (dial.isLocked || guardedAfterWake) {
                window.decorView.removeCallbacks(restorePanel)
                guardedAfterWake = false
                unlockingBySpent = true
                try { dial.unlock() } finally { unlockingBySpent = false }
                dial.clearWakeBlackoutImmediately()
                dial.sleepBackdropFade = 0f
                sleepStage.unlocked(bySwipe = true)
            }
            if (holding) holdScreen(true) else announceHold()
        }
        dial.displayAwake = takesUpdates(display?.state) && !on
        armSleep()
    }

    private fun beginDim() { beginDimInner(); sendMirror() }
    private fun beginDimInner() {
        if (!sleepStage.doubleTap(SystemClock.uptimeMillis())) return
        dial.scrollUpFromEmptyTimerIfNeeded()
        cancelSleepTimers()
        // Let go of the display NOW, not when the dim ends. Releasing the hold makes the
        // window manager drop a wakelock flagged ON_AFTER_RELEASE, which the power manager
        // counts as fresh user activity; released 40 ms before the power-off, that poke
        // landed after it and lit the display straight back up (seen 2026-09-17). Released
        // here, it is spent during the dim, and the off 7.5 s later has nothing to fight.
        // The dim itself is a view and needs no hold to keep applying.
        if (holding) holdScreen(false)
        dial.setRingsClosed(true, DoubleTapSleep.VEIL_IN_MS)
        dial.videoPaused = true // the video stops on its frame while the panel dims
        // A veil only, never the backlight: a fixed brightness override is BRIGHTER than a
        // panel auto-brightness has turned right down (0.045 over 0.019, seen 2026-10-30).
        val v = veil ?: View(this).apply {
            setBackgroundColor(Color.BLACK)
            alpha = 0f
            isClickable = false
        }.also { veil = it }
        if (v.parent == null) addContentView(v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Faded in, as the backlight's ramp used to fade the old dim; put up at once it
        // read as a cut. From wherever it is, should a called-off dim still be fading out.
        // The player darkens its backdrop in the scene. Its artwork and controls stay lit.
        val foregroundVeil = if (dial.isShowingMediaPage()) 0f else DoubleTapSleep.VEIL_ALPHA
        animateDimVeil(v, foregroundVeil, 0f, 1f, DoubleTapSleep.VEIL_IN_MS)
        Log.i(TAG, "double tap: dimmed and let go — HyperOS powers the display down on its rear timeout")
    }

    private fun animateDimVeil(
        v: View,
        targetAlpha: Float,
        targetSliderAlpha: Float,
        targetBackdropFade: Float,
        durationMs: Long,
    ) {
        dimAnimator?.cancel()
        val fromAlpha = v.alpha
        val fromSliderAlpha = dial.sleepSliderAlpha
        val fromBackdropFade = dial.sleepBackdropFade
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener {
                val progress = it.animatedFraction
                v.alpha = fromAlpha + (targetAlpha - fromAlpha) * progress
                dial.sleepSliderAlpha =
                    fromSliderAlpha + (targetSliderAlpha - fromSliderAlpha) * progress
                dial.sleepBackdropFade =
                    fromBackdropFade + (targetBackdropFade - fromBackdropFade) * progress
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (dimAnimator !== animation) return
                    dimAnimator = null
                    if (targetAlpha == 0f && !sleepStage.dimming) {
                        (v.parent as? ViewGroup)?.removeView(v)
                    }
                }
            })
        }
        dimAnimator = animator
        animator.start()
    }

    /**
     * End the dim: either the display has gone off under it ([off]), and the panel tidies
     * up behind a dark screen, or a second double tap called it off and the panel is back
     * at full brightness with its ordinary sleep timer running.
     */
    private fun endDim(off: Boolean) { endDimInner(off); sendMirror() }
    private fun endDimInner(off: Boolean) {
        sleepStage.reset()
        val restoreWakeSlider = !off && !dial.config.skipWakeSlider
        if (restoreWakeSlider) {
            guardedAfterWake = true
            dial.sleepBackdropFade = 1f
            dial.wakeBlackout = true
            dial.lock()
        }
        veil?.let { v ->
            dimAnimator?.cancel()
            dimAnimator = null
            if (off) {
                // Dark already: nothing to see it go.
                v.alpha = 0f
                dial.sleepBackdropFade = 0f
                (v.parent as? ViewGroup)?.removeView(v)
            } else {
                // Called off in front of somebody: faded out, as it came.
                animateDimVeil(
                    v, 0f, 1f, if (restoreWakeSlider) 1f else 0f,
                    DoubleTapSleep.VEIL_OUT_MS,
                )
            }
        }
        if (off) {
            Log.i(TAG, "double tap: the display went off — dim over")
            sleptByDoubleTap = true
            sleepStage.wentOff()
            // Said again: the hold went at the dim's start, but a notification waking the
            // app during the dim can have cleared its dozing flag while the hold stayed off.
            announceHold()
            // Full brightness again only once the display is dark, so the next wake is
            // not a frame of the dim.
            window.decorView.postDelayed(restoreBrightness, 1_500)
        } else {
            restoreBrightness.run()
            if (!restoreWakeSlider) dial.setRingsClosed(false, DoubleTapSleep.VEIL_OUT_MS)
            dial.videoPaused = false // called off: it starts over from that frame
            if (restoreWakeSlider) {
                Log.i(TAG, "double tap: restored the wake slider with the background fade")
            }
            // A lock that ran out during the dim queued its hand-back and is letting go:
            // called off, somebody is looking — keep it, as a swipe in that window does
            // (onUnlocked). Left queued, the hold came back with awaitingDoze still set and
            // the fallback unlocked the panel in front of them half a minute later.
            window.decorView.removeCallbacks(restorePanel)
            awaitingDoze = false
            holdScreen(true)
            armSleep()
        }
    }

    private val restoreBrightness = Runnable {
        window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
    }

    private fun holdScreen(on: Boolean) {
        // No holds while the double tap's dim runs either: the double tap's own second
        // touch reaches the view after the dim begins, and the view's touch handling
        // re-took the hold a millisecond after it was released — so the flag never
        // stayed cleared and the display never let go (seen in the wakelock history).
        // Nor in a pocket: the back is switched off for it, and a notification's hold there
        // (onNeedsScreen, the lock) is a request to light it inside the pocket.
        if (on && (sleptByDoubleTap || sleepStage.dimming || pocketed || aodSleepRequested)) {
            if ((window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) == 0) {
                holding = false
            }
            return
        }
        // Covered, it never says it lets go ([setCovered]): the back is the guest hold's.
        if (!on && covered) return
        if (on) {
            if (!covered) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        holding = on
        // Tell the supervisors. They will otherwise recover a panel that is not lost, and
        // recovery lights the display — see IRearService.setDozing.
        announceHold()
    }

    /**
     * Let the display go and put the rear power group out now, instead of leaving it lit
     * until MIUI's own screen timeout expires (about ten seconds later — long enough for a
     * notification wake to land just before the timeout and be dropped).
     */
    private fun releaseDisplayNow() {
        holdScreen(false)
        sendBroadcast(Intent(ACTION_SLEEP_NOW).setPackage(packageName))
    }

    /** Whether this instance has said its hold since it landed on the rear. */
    private var holdSaidOnPanel = false

    /**
     * Said once more when the panel first finds itself on the rear (onResume, the move's
     * configuration change), after onStart's on display 0: that is the panel the app
     * process means, and it costs one broadcast to be sure it has heard.
     */
    private fun announceHoldOnPanel() {
        if (holdSaidOnPanel || display?.displayId != Panel.DISPLAY_ID) return
        holdSaidOnPanel = true
        announceHold()
    }

    /** Tells the app process whether the panel holds the display. */
    private fun announceHold() {
        sendBroadcast(
            Intent(ACTION_DOZING).setPackage(packageName)
                .putExtra(EXTRA_DOZING, !holding),
        )
    }

    private var holding = true

    /** Last guard sent, null before the first: each instance says it once, then on changes. */
    private var guardSent: Triple<Boolean, Boolean, Boolean>? = null

    /**
     * Tells the app process (and through it the shell) whether the panel is guarded — the lock
     * slider up, which is also the pocket lock and always-on's resting state. Rides on the
     * mirror, which the view publishes whenever either changes.
     */
    private fun announceGuard(guarded: Boolean, controlCenter: Boolean = false, panelAod: Boolean = false) {
        val state = Triple(guarded, controlCenter, panelAod)
        if (guardSent == state) return
        guardSent = state
        sendBroadcast(
            Intent(ACTION_GUARDED).setPackage(packageName)
                .putExtra(EXTRA_GUARDED, guarded)
                .putExtra(EXTRA_CONTROL_CENTER, controlCenter)
                .putExtra(EXTRA_PANEL_AOD, panelAod),
        )
    }

    private var lastMirror: RearDialView.Mirror? = null
    /** The back's state for the front screen's preview; the dim rides along, it being the window's, not the view's. */
    private fun sendMirror() {
        val m = lastMirror ?: return
        sendBroadcast(
            Intent(ACTION_MIRROR).setPackage(packageName)
                .putExtra(EXTRA_MIRROR_PAGE, m.page).putExtra(EXTRA_MIRROR_AOD, m.aod)
                .putExtra(EXTRA_MIRROR_LOCKED, m.locked).putExtra(EXTRA_MIRROR_RINGS, m.ringsClosed)
                .putExtra(EXTRA_MIRROR_TABLE, m.tableGlow).putExtra(EXTRA_MIRROR_CORNER, m.corner)
                .putExtra(EXTRA_MIRROR_DIM, sleepStage.dimming),
        )
    }


    /**
     * ALWAYS-ON (config.alwaysOn). The resting page is dim and frozen, with its backdrop
     * faded away. The unlock slider is temporary; dismissing it returns to this idle state
     * without powering the rear display off.
     */
    private var aodOn = false
    private var flipPeekActive = false
    private val aodActiveOrPeek: Boolean get() = aodOn || flipPeekActive
    private var inAod = false
    private var aodSleepRequested = false
    private var aodSleepWentDark = false
    private var aodSleepRequestedAt = 0L
    private var aodSliderRevealed = false

    private fun setAodSliderShown(shown: Boolean) {
        aodSliderRevealed = shown
        if (::dial.isInitialized) dial.aodSliderShown = shown
    }
    private var normalPreferredDisplayModeId = 0
    private var normalPreferredRefreshRate = 0f
    /** The spent lock's hand-back (restorePanel) is unlocking, not a finger on the slider. */
    private var unlockingBySpent = false
    private var sliderTouch = false
    private var aodTapDown = false
    private var aodTapX = 0f
    private var aodTapY = 0f
    private var aodTapAt = 0L
    private var lastIdleAodTapAt = 0L
    private var lastIdleAodTapX = 0f
    private var lastIdleAodTapY = 0f
    private var lastLockedAodTapAt = 0L
    private var lastLockedAodTapRaisedSlider = false
    private var lastLockedAodTapX = 0f
    private var lastLockedAodTapY = 0f
    private var lockedAodTapDown = false
    private var lockedAodTapMoved = false
    private var directAodWakeAt = 0L
    private var aodDoubleTapConsumed = false
    private val directAodWake = Runnable {
        if (directAodWakeAt != 0L && aodActiveOrPeek && inAod && dial.config.skipWakeSlider) {
            directAodWakeAt = 0L
            exitAod()
        }
    }

    private fun startFlipPeekAod() {
        syncPowerPolicy(forceArm = false)
        if (aodOn || covered || pocketed) return
        flipPeekActive = true
        cancelUnlockTimeoutSleep()
        cancelAodSleepFailure()
        window.decorView.removeCallbacks(restorePanel)
        aodSleepRequested = false
        aodSleepWentDark = false
        aodSleepRetryCount = 0
        sleptByDoubleTap = false
        sleptDark = false
        guardedAfterWake = false
        enterAod(forceReassert = true, instantStatic = true)
        Log.i(TAG, "flip-to-peek: entered static AOD look")
    }

    private fun endFlipPeekAod() {
        if (!flipPeekActive) return
        flipPeekActive = false
        window.decorView.removeCallbacks(directAodWake)
        cancelAodSleepFailure()
        cancelUnlockTimeoutSleep()
        window.decorView.removeCallbacks(endPeek)
        cancelSleepTimers()
        inAod = false
        aodSleepRequested = false
        aodSleepWentDark = false
        setAodSliderShown(false)
        dial.aodPeek = false
        dial.aod = false
        if (dial.isLocked) {
            unlockingBySpent = true
            try { dial.unlock() } finally { unlockingBySpent = false }
        }
        announceGuard(false, false, false)
        sleptDark = true
        releaseDisplayNow()
        Log.i(TAG, "flip-to-peek: ended AOD look for sleep")
    }

    private fun enterAod(forceReassert: Boolean = false, instantStatic: Boolean = false) {
        if (!aodActiveOrPeek || pocketed) return
        if (dial.urgentShowing) return
        cameraSwipe?.clear()
        faceUnlock.cancel()
        if (inAod) {
            if (forceReassert) {
                cancelUnlockTimeoutSleep()
                cancelAodSleepFailure()
                if (instantStatic) {
                    setAodSliderShown(false)
                    dial.snapToStaticAod()
                    if (dial.isLocked) {
                        unlockingBySpent = true
                        try { dial.unlock() } finally { unlockingBySpent = false }
                    }
                }
                holdScreen(true)
                announceGuard(true, dial.controlCenterUp, true)
                updateAodRefreshRate()
            }
            return
        }
        if (sleepStage.dimming) {
            sleepStage.reset()
            dimAnimator?.cancel()
            dimAnimator = null
            veil?.let { v ->
                v.alpha = 0f
                (v.parent as? ViewGroup)?.removeView(v)
            }
            dial.sleepBackdropFade = 0f
            dial.videoPaused = false
        }
        cancelUnlockTimeoutSleep()
        cancelAodSleepFailure()
        inAod = true
        aodSleepRequested = false
        aodSleepWentDark = false
        aodSleepRetryCount = 0
        setAodSliderShown(false)
        sleptDark = false
        sleptByDoubleTap = false
        guardedAfterWake = false
        lastIdleAodTapAt = 0L
        lastLockedAodTapAt = 0L
        lastLockedAodTapRaisedSlider = false
        lockedAodTapDown = false
        dial.clearWakeBlackoutImmediately()
        dial.sleepBackdropFade = 0f
        aodTapDown = false
        sendBroadcast(Intent(ACTION_NOTIFICATIONS_SYNC).setPackage(packageName))
        cancelSleepTimers()
        // A spent lock still handing back is over: hide any existing slider before settling into AOD.
        window.decorView.removeCallbacks(restorePanel)
        awaitingDoze = false
        holdScreen(true)
        if (instantStatic) {
            dial.snapToStaticAod()
        } else {
            dial.aod = true
            dial.setRingsClosed(true, RearDialView.AOD_FADE_MS)
        }
        if (dial.isLocked) {
            unlockingBySpent = true
            try { dial.unlock() } finally { unlockingBySpent = false }
        }
        announceGuard(true, dial.controlCenterUp, true)
        updateAodRefreshRate()
        Log.i(TAG, "always-on: dimmed and frozen, waiting for tap to wake")
    }

    private fun frontLocked(): Boolean {
        val power = runCatching { getSystemService(PowerManager::class.java) }.getOrNull()
        if (power != null && !power.isInteractive) return true
        return runCatching { getSystemService(KeyguardManager::class.java).isKeyguardLocked }.getOrDefault(true)
    }

    private fun settleLockedAod() {
        if (!aodActiveOrPeek || !inAod) return
        val hadSlider = dial.isLocked || aodSliderRevealed
        if (dial.isLocked) {
            unlockingBySpent = true
            try { dial.unlock() } finally { unlockingBySpent = false }
        }
        setAodSliderShown(false)
        lastIdleAodTapAt = 0L
        lastLockedAodTapAt = 0L
        lastLockedAodTapRaisedSlider = false
        lockedAodTapDown = false
        if (hadSlider) Log.i(TAG, "always-on: front locked; returned to touchless idle")
    }

    private fun exitAod() {
        if (!inAod) return
        val wasFlipPeek = flipPeekActive
        flipPeekActive = false
        val stayingAsleep = aodSleepRequested || (display?.state?.let { !takesUpdates(it) } == true)
        window.decorView.removeCallbacks(directAodWake)
        cancelAodSleepFailure()
        cancelUnlockTimeoutSleep()
        inAod = false
        aodSleepRequested = false
        aodSleepWentDark = false
        setAodSliderShown(false)
        lastIdleAodTapAt = 0L
        lastLockedAodTapAt = 0L
        lastLockedAodTapRaisedSlider = false
        lockedAodTapDown = false
        window.decorView.removeCallbacks(endPeek)
        dial.aodPeek = false
        dial.aod = false
        dial.setRingsClosed(false, RearDialView.AOD_FADE_MS)
        announceGuard(dial.isLocked || dial.controlCenterUp, dial.controlCenterUp, false)
        if (wasFlipPeek) {
            sendBroadcast(Intent(ACTION_FLIP_PEEK_CANCELLED).setPackage(packageName))
        }
        restoreBrightness.run()
        updateAodRefreshRate()
        if (!stayingAsleep) {
            holdScreen(true)
            armSleep()
        }
        Log.i(TAG, "always-on: unlocked — the full panel is back")
    }

    @Volatile private var batteryPercent = 100
    @Volatile private var batteryCharging = false

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    refreshBatteryState(intent)
                    syncPowerPolicy(forceArm = false)
                }
                Intent.ACTION_TIME_TICK, NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> {
                    syncPowerPolicy(forceArm = false)
                }
                android.app.AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED -> {
                    dial.refreshClockAlarmsAndTimersNow()
                    sendBroadcast(Intent(ACTION_NOTIFICATIONS_SYNC).setPackage(packageName))
                    if (dial.hasActiveAlarmOrTimer()) ensureActiveVisibleInAodIfAsleep()
                }
            }
        }
    }

    private fun refreshBatteryState(intent: Intent?) {
        intent ?: return
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        if (level >= 0) batteryPercent = (level * 100) / scale
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        batteryCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
    }

    private fun isDndActive(): Boolean {
        val nm = getSystemService(NotificationManager::class.java) ?: return false
        return nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
    }

    private fun effectiveAodOn(): Boolean {
        val cfg = dial.config
        if (!cfg.alwaysOn) return false
        val cal = Calendar.getInstance()
        val minuteOfDay = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        return PowerSchedule.pauseReason(
            alwaysOn = cfg.alwaysOn,
            lowBatteryCutoff = cfg.lowBatteryAodCutoff,
            batteryPercent = batteryPercent,
            charging = batteryCharging,
            pauseOnDnd = cfg.aodPauseOnDnd,
            dndActive = isDndActive(),
            scheduleEnabled = cfg.aodScheduleEnabled,
            minuteOfDay = minuteOfDay,
            startMin = cfg.aodScheduleStartMin,
            endMin = cfg.aodScheduleEndMin,
        ) == PowerSchedule.PauseReason.NONE
    }

    private fun syncPowerPolicy(forceArm: Boolean) {
        val nextAod = effectiveAodOn()
        val nextTimeout = timeoutMs()
        val timeoutChanged = SleepTimerPolicy.timeoutChanged(lastTimeoutMs, nextTimeout)
        lastTimeoutMs = nextTimeout
        var arm = forceArm || timeoutChanged
        val aodChanged = aodOn != nextAod
        if (aodChanged) {
            aodOn = nextAod
            arm = true
            if (!aodOn && !flipPeekActive && inAod) {
                exitAod()
                dial.unlock()
                if (frontLocked() || timeoutMs() <= 0L) {
                    releaseDisplayNow()
                    return
                }
            }
        }
        if (arm) {
            if (timeoutChanged && !aodChanged) rearmSleepForTimeout() else armSleep()
        }
    }

    /**
     * A notification in always-on lifts the dim: the panel lights up fully with the card,
     * the slider still up and the page still guarded, and dims again once the last card
     * has had its time — each new card starts that clock over, the lock's own renewal.
     *
     * "Had its time" is the strip's, not a clock's: the grace is only the least of it. A
     * burst plays its queued cards one after another for longer than that, and ending the
     * peek on the grace froze the page with the strip mid-card until the minute tick. So it
     * ends once the strip has retracted with nothing queued (RearDialView.noticesIdle),
     * looked at again every [PEEK_RECHECK_MS] — or at once on a display that is not lit,
     * where the strip draws no frames to get anywhere and nobody would see it.
     */
    private val endPeek: Runnable = Runnable {
        if (!dial.noticesIdle && display?.state == android.view.Display.STATE_ON) {
            window.decorView.postDelayed(endPeekRef, PEEK_RECHECK_MS)
            return@Runnable
        }
        dial.aodPeek = false
        updateAodRefreshRate()
    }

    /** [endPeek] re-arming itself needs a name for itself. */
    private val endPeekRef: Runnable get() = endPeek
    private fun peekForNotice() {
        if (!inAod) return
        // With always-on's own badges or glow the page stays as it is: they say it
        // (RearDialView.drawAodBadges, drawNoticeGlow).
        if (dial.config.aodNotices || dial.config.aodNoticeGlow) return
        dial.aodPeek = true
        updateAodRefreshRate()
        window.decorView.removeCallbacks(endPeek)
        window.decorView.postDelayed(endPeek, NOTICE_GRACE_MS)
    }

    /**
     * Woken from the double tap's sleep — by the double tap, a notification, the charger.
     * The slider is up and the page takes no touch but the slider's until it is swiped;
     * the lock running out puts the panel back to sleep, as it always did.
     */
    private var guardedAfterWake = false

    // ---- the pocket: PocketWatch, in the app process, switches the back off and on ----
    /**
     * The back is switched off for a pocket (PocketWatch), and not out of it yet. No hold is
     * taken meanwhile — see holdScreen — so nothing here can light it back up in the pocket.
     */
    private var pocketed = false

    /**
     * Into the pocket: the shell has switched the back off. Let go of the display — which
     * also tells the supervisors the panel is asleep on purpose, not lost (announceHold) — and
     * stand the sleep timer down: it has nothing to do until the way out.
     */
    private fun intoPocket() {
        faceUnlock.cancel()
        pocketed = true
        cancelSleepTimers()
        holdScreen(false)
        Log.i(TAG, "pocket: switched off for a pocket — no holds until out of it")
    }

    /**
     * Out of the pocket. With [restore] the back is being switched on again, and comes back
     * as it was but ALWAYS GUARDED: the full panel with its slider up and the page taking no
     * touch but the slider's (guardedAfterWake, the double tap's wake); always-on as it was,
     * its slider up anyway. Over a guest ([guest]) nothing: no slider can go over another
     * app, and a lock raised behind it would only run out and let the back go under the
     * guest. Without [restore] the pocket was called off (the switch, the service going) and
     * the back stays as it is — only holds are allowed again.
     */
    private fun outOfPocket(restore: Boolean, guest: Boolean) {
        if (!pocketed && !restore) return
        pocketed = false
        if (!restore) return
        Log.i(TAG, "pocket: out of it — back as it was, the slider up${if (guest) " (a guest on top: no slider over it)" else ""}")
        if (!guest && !inAod) {
            if (aodOn && (dial.config.aodFlexMode || frontLocked())) {
                enterAod(forceReassert = true)
            } else {
                guardedAfterWake = !dial.config.skipWakeSlider
                // lockPanel: a spent lock's hand-back called off, the hold back, the slider up if enabled
                lockPanel(guardPage = !dial.config.skipWakeSlider)
            }
        } else if (inAod) {
            holdScreen(true)
            announceGuard(true, dial.controlCenterUp, true)
        }
        // Lit already (somebody lit it in the pocket, and the holds were refused) the
        // display-state edge has been and gone: the hold is taken here. Dark, the edge to
        // come takes it (onDisplayState), and this only asks for what it will.
        if (display?.state == android.view.Display.STATE_ON) holdScreen(true)
        armSleep()
    }

    /**
     * Let the display go, thirty seconds after the last reason to hold it.
     *
     * THE HOLD IS THE EXPENSIVE THING, not the drawing — or rather, the hold is what
     * makes the drawing happen at all. Lit, the panel costs about 110% of one core with
     * media playing, measured over twelve minutes. Released, MIUI dozes the rear screen
     * and the panel stops drawing into it entirely (see RearDialView.displayAwake), which
     * takes that to nothing while leaving the last frame on the glass.
     *
     * Re-armed rather than one-shot: every reason to be awake — a touch, a notification,
     * the display being lit by anything at all — pushes it back another thirty seconds,
     * so the panel sleeps thirty seconds after you stop caring about it rather than
     * thirty seconds after it started.
     */
    private val sleepPanel: Runnable = Runnable {
        val armedAt = sleepArmedAtMs
        sleepArmedAtMs = 0L
        if (covered || inAod || sleepStage.dimming || awaitingDoze || sleptByDoubleTap) return@Runnable
        val currentTimeout = timeoutMs()
        if (currentTimeout <= 0L) return@Runnable
        if (armedAt != 0L) {
            // The effective timeout may have grown since this countdown was armed (charger
            // connected, battery recovered, low-battery cutoff lifted): wait out the rest.
            val remaining = SleepTimerPolicy.remainingMs(armedAt, SystemClock.uptimeMillis(), currentTimeout)
            if (remaining > 0L) {
                lastTimeoutMs = currentTimeout
                sleepArmedAtMs = armedAt
                window.decorView.removeCallbacks(prepareIdle)
                window.decorView.postDelayed(
                    prepareIdle,
                    (remaining - IdleMotion.leadMs(remaining)).coerceAtLeast(0L),
                )
                window.decorView.postDelayed(sleepPanel, remaining)
                return@Runnable
            }
        }
        // Finger is currently down or Control Center is open: never time out mid-interaction.
        if (isTouchCurrentlyActive() || dial.controlCenterUp) { armSleep(); return@Runnable }
        // An alarm or timer ringing: lit for as long as it is.
        if (dial.urgentShowing) { armSleep(); return@Runnable }
        // Stopped behind a guest app: letting go would tell the app process the panel is
        // dozing, which pauses the shell service's guest checks while the guest is in plain
        // view. Stopped with the rear still lit is that — something is in front of the panel
        // — and only then: stopped because the rear went dark, the panel must still say so.
        // onStart arms the countdown again.
        if (!started && display?.state == android.view.Display.STATE_ON) return@Runnable
        if (aodOn) enterAod() else {
            dial.scrollUpFromEmptyTimerIfNeeded()
            releaseDisplayNow()
        }
    }

    private fun timeoutMs(): Long = PowerSchedule.effectiveTimeoutMs(
        configuredTimeoutMs = RearTimeout.ms(dial.config.rearTimeoutSeconds),
        lowBatteryCutoff = dial.config.lowBatteryAodCutoff,
        batteryPercent = batteryPercent,
        charging = batteryCharging,
    )

    /**
     * Start the countdown again, or cancel it outright if the panel is meant to stay up.
     *
     * Safe to call as often as anything likes; it removes its own callback first.
     */
    private var sleepArmedAtMs = 0L
    private var lastTimeoutMs = Long.MIN_VALUE

    private fun cancelSleepTimers() {
        window.decorView.removeCallbacks(prepareIdle)
        window.decorView.removeCallbacks(sleepPanel)
        sleepArmedAtMs = 0L
    }

    private val prepareIdle = Runnable {
        if (!started || covered || inAod || sleepStage.dimming || awaitingDoze || sleptByDoubleTap ||
            isTouchCurrentlyActive() || dial.urgentShowing || timeoutMs() <= 0L
        ) return@Runnable
        dial.prepareForIdle()
        sendBroadcast(Intent(ACTION_PREPARE_IDLE).setPackage(packageName))
    }

    private fun armSleep() {
        cancelSleepTimers()
        val delayMs = timeoutMs()
        lastTimeoutMs = delayMs
        if (covered || inAod) return
        if (delayMs <= 0L) return
        sleepArmedAtMs = SystemClock.uptimeMillis()
        window.decorView.postDelayed(prepareIdle, delayMs - IdleMotion.leadMs(delayMs))
        window.decorView.postDelayed(sleepPanel, delayMs)
    }

    /** Re-arm after the effective timeout changed without restarting an already-running countdown. */
    private fun rearmSleepForTimeout() {
        val delayMs = timeoutMs()
        lastTimeoutMs = delayMs
        val armedAt = sleepArmedAtMs
        cancelSleepTimers()
        if (covered || inAod) return
        if (delayMs <= 0L) return
        val now = SystemClock.uptimeMillis()
        val effectiveArmedAt = if (armedAt != 0L) armedAt else now
        val remaining = SleepTimerPolicy.remainingMs(effectiveArmedAt, now, delayMs)
        sleepArmedAtMs = effectiveArmedAt
        window.decorView.postDelayed(prepareIdle, (remaining - IdleMotion.leadMs(remaining)).coerceAtLeast(0L))
        window.decorView.postDelayed(sleepPanel, remaining)
    }

    /**
     * The lock ran out with nobody swiping: let the display go, then put the panel back.
     *
     * The order is the instruction's — sleep first, and the artwork and the player come
     * back after. The restore is delayed past MIUI's own power-down rather than run
     * immediately, so the disc sliding back in and the media page returning happen behind
     * a dark screen. What matters is not that the movement is seen; it is that the panel
     * is not still showing a lock the next time it is.
     *
     * If someone lights the panel deliberately during those few seconds they will see the
     * restore happen, which is correct — the lock has expired, and watching it hand back
     * is better than being shown a slider that is no longer guarding anything.
     */
    private val restorePanel = Runnable {
        val fallback = awaitingDoze
        awaitingDoze = false
        // The dark-edge hand-back only runs while the display is still dark: a display that
        // relit in the meantime has already cancelled it (onDisplayState(true)), and running
        // it anyway would unlock the panel in front of whoever lit it.
        if (!fallback && display?.state == android.view.Display.STATE_ON) return@Runnable
        if (!sleepStage.dimming) dial.sleepBackdropFade = 0f
        dial.clearWakeBlackoutImmediately()
        // Not a swipe: a panel put to sleep by the double tap stays guarded on its next wake.
        unlockingBySpent = true
        try { dial.unlock() } finally { unlockingBySpent = false }
        // The fallback (a display that never went dark) leaves a lit panel unlocked with no
        // hold and no countdown; take both back so it sleeps again by its own clock.
        if (fallback && display?.state == android.view.Display.STATE_ON) {
            holdScreen(true)
            armSleep()
        }
    }

    private fun onLockSpent() {
        if (dial.urgentShowing) return
        guardedAfterWake = false
        if (inAod) {
            // Nobody swiped: hide the unlock slider and remain on clean always-on until the next tap.
            unlockingBySpent = true
            try { dial.unlock() } finally { unlockingBySpent = false }
            aodSliderRevealed = false
            return
        }
        if (aodOn && !sleepStage.dimming && !pocketed && !sleptByDoubleTap) {
            enterAod()
            return
        }
        releaseDisplayNow()
        awaitingDoze = true
        window.decorView.removeCallbacks(restorePanel)
        // A FALLBACK, not the plan. The panel hands back when the display is actually seen
        // to go out — see onDisplayState — because how long that takes is MIUI's business
        // and not ours. Timing it was the first attempt and it was wrong by a mile: the
        // hand-back was set for five and a half seconds and the display went dark after
        // eleven, so the lock vanished in front of somebody while the screen was still lit,
        // which is precisely the bug this pair of changes is about. This only exists so a
        // display that never dozes at all cannot leave the panel locked for good.
        window.decorView.postDelayed(restorePanel, SLEEP_FALLBACK_MS)
    }

    /** Waiting for the display to actually go out after the lock let go of it. */
    private var awaitingDoze = false

    /**
     * The rear display changed power state.
     *
     * TWO things hang off this, and they are opposite ends of the same sleep.
     *
     * Going DARK is the signal to hand the panel back: the lock has run out, the display
     * has gone, and the artwork and the player can return behind it where nobody watches
     * them do it. That is the instruction's order — sleep, and then put things back.
     *
     * Coming back LIT is when the screen hold is taken again, and only after the display
     * has genuinely been dark. Re-taking it merely because the display reports itself on
     * was the first version and it stopped the sleep from ever happening: a display on its
     * way down is still on, and every property change on the way down handed the hold
     * straight back.
     */
    /**
     * Whether a display in this state will actually apply what is drawn to it.
     *
     * The suspended states are the point of this. MIUI parks the rear panel in
     * DOZE_SUSPEND, which keeps the last frame lit and drops everything after it — so a
     * panel that carries on animating into one is doing a hundred and twenty frames a
     * second of work that ends nowhere. Measured at about seventy per cent of a core.
     *
     * DOZE itself is not in the list. A dozing display still takes updates, and it is
     * what a genuine always-on mode looks like; refusing to draw to it would freeze the
     * clock on a panel somebody is reading.
     *
     * An unknown state counts as awake. Being wrong that way costs power; being wrong
     * the other way costs a panel that never draws again.
     */
    private fun takesUpdates(state: Int?): Boolean = when (state) {
        android.view.Display.STATE_OFF,
        android.view.Display.STATE_DOZE_SUSPEND,
        android.view.Display.STATE_ON_SUSPEND,
        -> false
        else -> true
    }

    private fun onDisplayState(on: Boolean) {
        if (!on) {
            faceUnlock.cancel()
            cancelAodSleepFailure()
            cancelUnlockTimeoutSleep()
            if (aodSleepRequested) aodSleepWentDark = true
            if (!inAod) sleptDark = true
            if (sleepStage.dimming) endDim(off = true)
            if (dial.wakeBlackout) dial.clearWakeBlackoutImmediately()
            if (!awaitingDoze) return
            awaitingDoze = false
            window.decorView.removeCallbacks(restorePanel)
            window.decorView.post(restorePanel)
            return
        }
        // A display that came back lit calls off any hand-back still queued from the dark
        // edge: unlocking it now would hand the panel back in front of somebody.
        window.decorView.removeCallbacks(restorePanel)
        awaitingDoze = false
        syncPowerPolicy(forceArm = false)
        if (aodSleepRequested) {
            val sleepAge = SystemClock.uptimeMillis() - aodSleepRequestedAt
            if (!frontLocked() && !dial.config.aodFlexMode &&
                (!aodSleepWentDark || sleepAge < AOD_SLEEP_WAKE_GUARD_MS)
            ) {
                Log.i(TAG, "always-on: rear display relit during sleep transition; requesting sleep again")
                retryAodSleep()
                return
            }
            wakeAodAfterSleep()
            return
        }
        aodSleepRequested = false
        if (sleepStage.dimming) endDim(off = false)
        // Lit again after the dim's sleep: no longer paused. The display coming on is what
        // starts the video over (RearDialView.displayAwake), with its frame faded from.
        dial.videoPaused = false
        dial.refreshClockAlarmsAndTimersNow()
        sendBroadcast(Intent(ACTION_NOTIFICATIONS_SYNC).setPackage(packageName))
        // Every wake after sleep (timeout, expired lock, or double tap) raises the slider
        // over a black ground when AOD is off unless Skip Wake Slider is enabled.
        val wokeFromSleep = sleptByDoubleTap || sleepStage.guardsWake || sleptDark
        sleptByDoubleTap = false // lit by something real: holds mean something again
        sleptDark = false
        if (!aodActiveOrPeek && (dial.config.skipWakeSlider || !wokeFromSleep)) dial.setRingsClosed(false, RearDialView.AOD_FADE_MS) // awake after sleep: the rings open
        if (!sleepStage.dimming) dial.sleepBackdropFade = 0f
        if (!aodActiveOrPeek && wokeFromSleep) {
            if (dial.config.skipWakeSlider) {
                guardedAfterWake = false
                dial.clearWakeBlackoutImmediately()
                dial.setRingsClosed(false, RearDialView.AOD_FADE_MS)
                sleepStage.unlocked(bySwipe = true)
            } else {
                // the slider up, the page guarded with black backdrop, until unlocked
                guardedAfterWake = true
                dial.wakeBlackout = true
                dial.sleepSliderAlpha = 1f
                dial.lock()
            }
        }
        if (!awaitingDoze) holdScreen(true)
        if (aodActiveOrPeek) { enterAod(forceReassert = true, instantStatic = flipPeekActive) }
        if (aodActiveOrPeek && inAod && !frontLocked() && !dial.config.skipWakeSlider && !aodSliderRevealed) {
            setAodSliderShown(false)
            updateAodRefreshRate()
        }
        // Lit again, for whatever reason. Start the clock over rather than letting a
        // stale countdown put it straight back to sleep.
        armSleep()
    }

    /**
     * Take the screen hold back the moment the display is genuinely lit again.
     *
     * This is what stops the sleep above from being permanent. The panel is meant to be
     * always-on — the user asked for that explicitly and onCreate says so — and a flag
     * dropped to allow one doze must not leave the panel following the system timeout
     * forever after. Whatever lights the display next, a notification or a thumb, this
     * puts the hold back.
     */
    private val litEdge = LitEdge()

    /**
     * Tell [litEdge] what the rear display already is, the first time the panel finds
     * itself on it (onResume, or the move's configuration change). Before this a freshly
     * created panel took its first display change for a wake — the refresh rate dropping
     * three seconds after a touch called off the double tap's dim, or put a panel in use
     * into always-on. Not on display 0: that is the placement's stop on the way, and its
     * state says nothing about the rear. LitEdge takes only the first seed, so the resumes
     * after it cannot swallow an edge.
     */
    private fun seedLitEdge() {
        val d = display ?: return
        if (d.displayId != Panel.DISPLAY_ID) return
        litEdge.seed(d.state == android.view.Display.STATE_ON)
    }

    private val displayListener = object :
        android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != display?.displayId) return
            val state = display?.state
            // Only on an edge: a lit display changing its refresh rate is not one (LitEdge).
            // And only the rear's: display 0's changes during the placement would be taken
            // for the first report, and the seed after the move would then count for nothing.
            if (displayId == Panel.DISPLAY_ID) {
                litEdge.next(state == android.view.Display.STATE_ON)?.let(::onDisplayState)
            }
            // Separate from the question above, which is about the LOCK handing back.
            // This one is about whether drawing reaches anything at all.
            dial.displayAwake = takesUpdates(state) && !covered
        }
    }

    /**
     * Immersive mode, but ONLY once we are actually on the rear panel.
     *
     * Defence in depth behind the eviction guard below: system bars are the user's
     * manual way out. If placement fails and the eviction guard also fails or is slow,
     * an activity that has already hidden the bars leaves no escape but adb — which is
     * exactly how the device became unusable once. Hiding chrome on a display we were
     * never meant to occupy buys nothing and costs the only exit.
     */
    private fun hideBars() {
        if (display?.displayId != Panel.DISPLAY_ID) return
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // The status bar can reappear after the display move — re-assert.
        if (hasFocus) {
            hideBars()
            updateAodRefreshRate()
        }
    }

    /**
     * Self-eviction guard. This activity is fullscreen, immersive and excluded from
     * recents — deliberately, for a panel nobody touches. On the MAIN display those
     * same properties make it a trap with no user-reachable way out, and it is sized
     * for 904x572 so it squats as a small box in the corner.
     *
     * It is legitimately on display 0 briefly by design: the placement technique is
     * launch-on-0-then-move, because the rear panel rejects direct launches. So this
     * allows a grace period for the move to land, then evicts itself.
     *
     * This is not hypothetical — a failed move left the device unusable until it was
     * force-stopped over adb. Never remove this guard, and never raise the grace
     * period to hide a placement bug.
     *
     * The deadline anchors to `strandedSinceMs`, set once on the FIRST wrong-display
     * detection — not to "now" on every call. armEvictionTimer() runs from both
     * onResume() and onConfigurationChanged(), and if a `removeCallbacks` +
     * `postDelayed(STRAND_GRACE_MS)` pair ran on every arm, lifecycle churn faster
     * than the grace period would restart the clock each time and defer eviction
     * indefinitely. That is not contrived — this project's own incident forensics
     * showed exactly that kind of repeated, system-driven resume/config-change churn
     * around the original stranding failure.
     */
    /**
     * Positive identification that we are on the MAIN display, independent of
     * Activity.getDisplay().
     *
     * Every identity-based signal on this device lies in exactly the failing case:
     * getDisplay(), dumpsys window displays and `am stack list` bounds all report
     * display 1 while the panel renders visibly on the FRONT screen. Panel power is
     * no good either — display 1 can be lit for MIUI's own reasons.
     *
     * Density is different because it is not a claim about identity, it is what the
     * layout is actually being measured with: this device runs the main display at
     * 520dpi and the rear panel at 450 (380 after its override). So if our own
     * configuration says 520, we are being laid out for the main display whatever
     * anything else asserts.
     *
     * Deliberately positive: it returns true only when the densities genuinely differ
     * AND ours matches the main display's. An unknown or identical density yields
     * false, so this can never evict a correctly-placed panel.
     */
    private fun onMainDisplayByDensity(): Boolean {
        val dm = getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager
        fun densityOf(id: Int): Int? = dm.getDisplay(id)?.let { d ->
            android.util.DisplayMetrics().also { d.getRealMetrics(it) }.densityDpi
        }
        val main = densityOf(android.view.Display.DEFAULT_DISPLAY) ?: return false
        val rear = densityOf(Panel.DISPLAY_ID) ?: return false
        if (main == rear) return false
        return resources.configuration.densityDpi == main
    }

    /**
     * Strand handling, in three stages: ESCAPE, then MOVE, then evict.
     *
     * This activity is fullscreen, immersive, excluded from recents and sized for the
     * rear panel. On the MAIN display those properties make it a trap with nothing
     * tappable — which is exactly what a user reported after an earlier version of this
     * removed the eviction guard entirely. Recovery-first was the right instinct;
     * leaving no fallback was not.
     *
     * Stage 1, immediately: show the system bars. That happens in armEvictionTimer()
     * the moment a wrong display is seen, not after any delay, because a trapped user
     * needs a way out before anything else is attempted.
     *
     * Stage 2: ask for a move back. Broadcast only — the corrective
     * moveRootTaskToDisplay needs shell privileges this process does not have, so
     * RearPanelService has to do it.
     *
     * Stage 3, if still stranded after STRAND_GRACE_MS: finish. Being trapped behind a
     * fullscreen window is worse than losing the panel, and the panel comes back on its
     * own. The grace period is what stops this firing during normal placement, which is
     * legitimately on display 0 for a moment by design.
     */
    private fun isOnRearDisplay(): Boolean =
        display?.displayId == Panel.DISPLAY_ID && !onMainDisplayByDensity()

    private val evictIfStranded = Runnable {
        if (isOnRearDisplay()) return@Runnable
        Log.w(TAG, "still on display ${display?.displayId} after the grace period — finishing")
        finish()
    }

    /** Stage 1 + 2. Cheap, and safe to run more than once. */
    /** When the last move was actually asked for. See the floor in [escapeAndRequestMove]. */
    private var lastEscapeMs = 0L

    /**
     * Show the way out, and ask to be moved back — but not without limit.
     *
     * THE BROADCAST COSTS A WINDOW TRANSITION. It ends in a request to place this
     * activity on the rear display, and system_server builds a Transition for every one
     * of those. This is armed from onResume AND onConfigurationChanged, and a display
     * move is itself a configuration change — so a move that does not take can arm the
     * next request that does not take either, as fast as the looper will carry it.
     *
     * That is not a hypothetical. system_server on this phone aborts with
     *
     *     JNI ERROR (app bug): global reference table overflow (max=51200)
     *
     * and the table is 39,814 instances of com.android.server.wm.Transition$Token — it
     * never releases them, so anything that asks for transitions in a loop eventually
     * takes the whole system down with it, and MIUI restarts. Roughly 25,000 tokens
     * accumulated in the two minutes between two of those crashes.
     *
     * Not releasing its own tokens is HyperOS's bug and cannot be fixed from here. Asking
     * for them faster than any display can answer is ours. Showing the system bars stays
     * unthrottled — it is local, idempotent, and it is the user's way out.
     */
    private fun escapeAndRequestMove() {
        WindowInsetsControllerCompat(window, window.decorView)
            .show(WindowInsetsCompat.Type.systemBars())
        val now = SystemClock.elapsedRealtime()
        if (now - lastEscapeMs < ESCAPE_FLOOR_MS) return
        lastEscapeMs = now
        sendBroadcast(Intent(ACTION_STRANDED).setPackage(packageName))
    }

    private fun armEvictionTimer() {
        window.decorView.removeCallbacks(evictIfStranded)
        if (isOnRearDisplay()) {
            strandedSinceMs = -1L
            return
        }
        // Wrong display. Give the user their way out and ask for a move on EVERY
        // arm, not once — a single failed move should not leave things stuck.
        escapeAndRequestMove()
        val now = SystemClock.elapsedRealtime()
        if (strandedSinceMs < 0) strandedSinceMs = now
        val remaining = STRAND_GRACE_MS - (now - strandedSinceMs)
        if (remaining <= 0) {
            evictIfStranded.run()
        } else {
            window.decorView.postDelayed(evictIfStranded, remaining)
        }
    }

    /** Between onResume and onPause — when the table lights may be watched for. */
    private var panelResumed = false

    /**
     * Tell the app process — and through it the shell — once the panel has drawn a frame
     * after resuming. The camera close brings the live panel in under the cover the moment
     * it is on the screen, rather than after polling the window dump. Two animation frames
     * on: the first is the traversal that draws the resumed window, the second runs after
     * that frame has been handed to the display.
     */
    private fun signalDrawn() {
        val view = window.decorView
        view.postOnAnimation {
            view.postOnAnimation {
                if (!isFinishing && !isDestroyed) {
                    sendBroadcast(Intent(ACTION_PANEL_DRAWN).setPackage(packageName))
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        cameraSwipe?.clear()
        panelResumed = true
        signalDrawn()
        // The decor may not have its display during onCreate. Apply the refresh vote
        // after attachment too, including a fresh install/restart with no AOD transition.
        window.decorView.post {
            if (!isFinishing && !isDestroyed) updateAodRefreshRate()
        }
        armEvictionTimer()
        seedLitEdge()
        announceHoldOnPanel()
        // Asked rather than assumed. The listener only fires on CHANGES, so a panel that
        // resumed into an already-suspended display would never be told.
        dial.displayAwake = takesUpdates(display?.state) && !covered
        if (!dial.displayAwake) Log.i(TAG, "resumed onto a display in state ${display?.state} — the panel stops drawing until it changes")
        syncPowerPolicy(forceArm = false)
        if (dial.displayAwake && aodOn && !inAod && !pocketed &&
            (dial.config.aodFlexMode || frontLocked())
        ) {
            enterAod(forceReassert = true)
        }
        sendBroadcast(Intent(ACTION_NOTIFICATIONS_SYNC).setPackage(packageName))
        armSleep()
    }

    // The display move surfaces here, not necessarily as a fresh onResume — the
    // manifest's configChanges list exists precisely to stop it recreating the
    // activity. Re-arm from both, or a move that lands late leaves the timer
    // running against stale information.
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        hideBars()
        updateAodRefreshRate()
        armEvictionTimer()
        seedLitEdge()
        dial.displayAwake = takesUpdates(display?.state) && !covered
        announceHoldOnPanel()
    }

    override fun onPause() {
        cameraSwipe?.pause()
        super.onPause()
        panelResumed = false
        window.decorView.removeCallbacks(evictIfStranded)
    }

    // Stopped behind a guest app, the sleep timer stands down (see sleepPanel); it starts
    // over on return.
    override fun onStart() {
        super.onStart()
        started = true
        // Only broadcast a live hold from the rear display when holding is true so a
        // stale false hold cannot clobber RearPanelService's WOKE -> dozing=false edge.
        if (display?.displayId == Panel.DISPLAY_ID && holding) announceHold()
        // onStop took these out of the queue while their state stayed live; put back the
        // ones still pending, at what is left of their delay.
        if (aodSleepFailureDueAt != 0L) {
            if (aodSleepRequested) {
                val remaining = (aodSleepFailureDueAt - SystemClock.uptimeMillis()).coerceAtLeast(0L)
                window.decorView.removeCallbacks(aodSleepFailureTimeout)
                window.decorView.postDelayed(aodSleepFailureTimeout, remaining)
            } else {
                aodSleepFailureDueAt = 0L
            }
        }
        if (unlockTimeoutDueAt != 0L) {
            val remaining = (unlockTimeoutDueAt - SystemClock.uptimeMillis()).coerceAtLeast(0L)
            window.decorView.removeCallbacks(unlockTimeoutSleep)
            window.decorView.postDelayed(unlockTimeoutSleep, remaining)
        }
        armSleep()
    }

    override fun onStop() {
        cameraSwipe?.clear()
        super.onStop()
        faceUnlock.cancel()
        started = false
        // Removed while stopped behind a guest, but their due times are kept: onStart
        // re-posts whichever is still pending instead of losing an active sleep grace.
        window.decorView.removeCallbacks(unlockTimeoutSleep)
        window.decorView.removeCallbacks(aodSleepFailureTimeout)
    }

    override fun onDestroy() {
        cameraSwipe?.clear()
        faceUnlock.cancel()
        stopLocalTimerRing()
        announceGuard(false, false, false)
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        try { unregisterReceiver(systemReceiver) } catch (_: Exception) {}
        window.decorView.removeCallbacks(directAodWake)
        cancelAodSleepFailure()
        cancelUnlockTimeoutSleep()
        window.decorView.removeCallbacks(restorePanel)
        window.decorView.removeCallbacks(restoreBrightness)
        dimAnimator?.cancel()
        dimAnimator = null
        cancelSleepTimers()
        window.decorView.removeCallbacks(endPeek)
        window.decorView.removeCallbacks(evictIfStranded)
        runCatching {
            (getSystemService(Context.DISPLAY_SERVICE)
                as android.hardware.display.DisplayManager)
                .unregisterDisplayListener(displayListener)
        }
        super.onDestroy()
    }
}

/** Pure sleep-timer arithmetic for RearActivity's re-arm and elapsed-time checks. */
internal object SleepTimerPolicy {
    fun timeoutChanged(lastTimeoutMs: Long, effectiveTimeoutMs: Long): Boolean =
        lastTimeoutMs != effectiveTimeoutMs

    /** Time left on a timer armed at [armedAtMs] under [effectiveTimeoutMs]; 0 when due or never. */
    fun remainingMs(armedAtMs: Long, nowMs: Long, effectiveTimeoutMs: Long): Long {
        if (effectiveTimeoutMs <= 0L) return 0L
        if (armedAtMs <= 0L) return effectiveTimeoutMs
        return (effectiveTimeoutMs - (nowMs - armedAtMs)).coerceAtLeast(0L)
    }
}
