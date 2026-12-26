package com.newrearui.launcher.service

import android.content.Intent
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.newrearui.launcher.data.ConfigStore
import com.newrearui.launcher.rear.RearActivity

/**
 * Passes other apps' notifications to the rear panel.
 *
 * This is the same mechanism KDE Connect uses to mirror notifications to a desktop, and
 * the same one the phone's other rear-screen tools use — both were already holding
 * notification access on this device when the feature was asked for. It needs the user
 * to grant it in Settings, which cannot be done from code and is the whole cost of the
 * feature.
 *
 * What crosses to the panel is deliberately small: the app's label, a title and one line
 * of text. Not the icon, not the actions, not the extras bundle. The panel draws a strip
 * of pixels on the back of a phone — it can hold a sentence, and anything more would be
 * collected for nothing.
 *
 * PRIVACY, and it is the reason this is off by default and behind its own switch: this
 * display faces AWAY from its owner. Everything it shows is shown to whoever is behind
 * them and not to them. A message that would be private on the front screen is on
 * display here, so the content line is a separate opt-in from the feature itself.
 */
class NotificationRelay : NotificationListenerService() {

    // What RelayWatch reads to know whether the relay needs binding again.
    override fun onListenerConnected() {
        RelayWatch.connected = true
        if (!matchingRegistered) {
            androidx.core.content.ContextCompat.registerReceiver(
                this, matching,
                android.content.IntentFilter().apply {
                    addAction(RearActivity.ACTION_DISMISS_NOTIFICATION)
                    addAction(RearActivity.ACTION_NOTIFICATIONS_SYNC)
                    addAction(RearActivity.ACTION_EXTERNAL_TIMER_COMMAND)
                    addAction(RearActivity.ACTION_EXTERNAL_ALARM_COMMAND)
                },
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            matchingRegistered = true
        }
        // Debug builds only: `adb shell am broadcast -a com.newrearui.launcher.DEBUG_UNBIND -p <pkg>`
        // drops the binding with access still granted — the state HyperOS left the release
        // in — so RelayWatch's rebind can be watched doing its job.
        if (com.newrearui.launcher.BuildConfig.DEBUG && !debugRegistered) {
            androidx.core.content.ContextCompat.registerReceiver(
                this, debugUnbind, android.content.IntentFilter(DEBUG_UNBIND),
                androidx.core.content.ContextCompat.RECEIVER_EXPORTED,
            )
            debugRegistered = true
        }
        // Whatever left the front while the relay was not bound, the back finds out now.
        sendActive()
        // And whatever is on the front already has been seen: an alert-once update of it is
        // not news, however long ago the relay last heard of it. See NotificationAlert.
        runCatching { activeNotifications }.getOrNull()?.let { all ->
            seen.seed(all.map { it.key })
        }
        syncExternalClockTimer()
        syncExternalClockAlarm()
    }

    @Volatile private var externalTimerSubKey: String? = null
    @Volatile private var externalTimerFrontKey: String? = null
    @Volatile private var lastExternalTimer: com.newrearui.launcher.rear.ExternalClockTimer =
        com.newrearui.launcher.rear.ExternalClockTimer.INACTIVE
    @Volatile private var externalAlarmSubKey: String? = null
    @Volatile private var externalAlarmFrontKey: String? = null
    @Volatile private var lastExternalAlarm: com.newrearui.launcher.rear.ExternalClockAlarm =
        com.newrearui.launcher.rear.ExternalClockAlarm.INACTIVE

    /** Every key posted, ongoing or not — see NotificationAlert.SeenKeys. */
    private val seen = NotificationAlert.SeenKeys()

    private var debugRegistered = false
    private val debugUnbind = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            Log.i(TAG, "debug: unbinding the relay, access left granted")
            requestUnbind()
        }
    }

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    @Volatile private var relayGeneration = 0
    @Volatile private var relayDestroyed = false

    private val relayWorker = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "notif-relay-ipc").apply { isDaemon = true }
    }

    private fun executeRelay(task: () -> Unit) {
        if (relayDestroyed || relayWorker.isShutdown) return
        try {
            relayWorker.execute(task)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Relay is tearing down.
        }
    }

    override fun onListenerDisconnected() {
        relayGeneration++
        RelayWatch.connected = false
        cleanupRelayState()
    }

    override fun onDestroy() {
        relayDestroyed = true
        relayGeneration++
        cleanupRelayState()
        relayWorker.shutdownNow()
        super.onDestroy()
    }

    private fun cleanupRelayState() {
        mainHandler.removeCallbacksAndMessages(null)
        if (matchingRegistered) runCatching { unregisterReceiver(matching) }
        matchingRegistered = false
        if (debugRegistered) runCatching { unregisterReceiver(debugUnbind) }
        debugRegistered = false
        externalTimerSubKey = null
        externalTimerFrontKey = null
        lastExternalTimer = com.newrearui.launcher.rear.ExternalClockTimer.INACTIVE
        externalAlarmSubKey = null
        externalAlarmFrontKey = null
        lastExternalAlarm = com.newrearui.launcher.rear.ExternalClockAlarm.INACTIVE
        leftAt.clear()
        synchronized(recentPosts) { recentPosts.clear() }
    }

    // ---- matching the front (PanelConfig.matchFrontNotifications) ----

    private var matchingRegistered = false

    private val matching = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            if (intent.action == RearActivity.ACTION_EXTERNAL_TIMER_COMMAND) {
                handleExternalTimerCommand(
                    command = intent.getStringExtra(RearActivity.EXTRA_TIMER_COMMAND).orEmpty(),
                    pkg = intent.getStringExtra(RearActivity.EXTRA_TIMER_PKG).orEmpty(),
                    key = intent.getStringExtra(RearActivity.EXTRA_NOTIFICATION_KEY).orEmpty(),
                    actionIndex = intent.getIntExtra(RearActivity.EXTRA_TIMER_ACTION_INDEX, -1),
                )
                return
            }
            if (intent.action == RearActivity.ACTION_EXTERNAL_ALARM_COMMAND) {
                handleExternalAlarmCommand(
                    command = intent.getStringExtra(RearActivity.EXTRA_ALARM_COMMAND).orEmpty(),
                    pkg = intent.getStringExtra(RearActivity.EXTRA_ALARM_PKG).orEmpty(),
                    alarmId = intent.getIntExtra(RearActivity.EXTRA_ALARM_ID, 0),
                    isRepeat = intent.getBooleanExtra(RearActivity.EXTRA_ALARM_REPEAT, false),
                    key = intent.getStringExtra(RearActivity.EXTRA_NOTIFICATION_KEY).orEmpty(),
                    actionIndex = intent.getIntExtra(RearActivity.EXTRA_ALARM_ACTION_INDEX, -1),
                )
                return
            }
            if (intent.action == RearActivity.ACTION_NOTIFICATIONS_SYNC) {
                syncExternalClockTimer()
                syncExternalClockAlarm()
                sendActive()
                return
            }
            if (!ConfigStore(this@NotificationRelay).load().matchFrontNotifications) return
            when (intent.action) {
                // Swiped away on the back: cleared on the front.
                RearActivity.ACTION_DISMISS_NOTIFICATION ->
                    intent.getStringExtra(RearActivity.EXTRA_NOTIFICATION_KEY)?.takeIf { it.isNotEmpty() }?.let { key ->
                        runCatching { cancelNotification(key.substringBefore('\u0000')) }.onFailure { Log.w(TAG, "dismiss failed: ${it.message}") }
                        BackNotices.removed(this@NotificationRelay, key)
                    }
            }
        }
    }

    /**
     * Dispatch a notification action PendingIntent by key and index (used for synced external
     * Clock timer/alarm controls on the rear screen).
     */
    private fun press(key: String, index: Int) {
        runCatching {
            val sbn = activeNotifications?.firstOrNull { it.key == key } ?: run { Log.w(TAG, "action $index: its notification is gone"); return }
            val acts = sbn.notification.actions?.toList().orEmpty()
            val action = acts.getOrNull(index) ?: run { Log.w(TAG, "action $index of ${sbn.packageName}: it has no such button now (${acts.size})"); return }
            val intent = action.actionIntent ?: run { Log.w(TAG, "action ${action.title}: nothing to send"); return }
            Log.i(TAG, "action ${action.title} of ${sbn.packageName}")
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                val options = android.app.ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                intent.send(this, 0, null, null, null, null, options.toBundle())
            } else intent.send()
        }.onFailure { Log.w(TAG, "action failed: ${it.message}") }
    }

    /** What is on the front now, every key, so the back drops what has left. */
    private fun sendActive() {
        if (!ConfigStore(this).load().matchFrontNotifications) return
        val keys = runCatching { activeNotifications }.getOrNull()?.map { it.key } ?: return
        BackNotices.keep(this, keys.toSet())
        sendBroadcast(
            Intent(RearActivity.ACTION_NOTIFICATIONS_ACTIVE).setPackage(packageName)
                .putExtra(RearActivity.EXTRA_NOTIFICATION_KEYS, keys.toTypedArray()),
        )
    }

    /** Gone from the front — swiped, tapped, cleared, withdrawn: gone from the back too. */
    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.key == externalTimerSubKey || sbn.key == externalTimerFrontKey) {
            if (sbn.key == externalTimerSubKey) externalTimerSubKey = null
            if (sbn.key == externalTimerFrontKey) externalTimerFrontKey = null
            syncExternalClockTimer()
        }
        if (sbn.key == externalAlarmSubKey || sbn.key == externalAlarmFrontKey) {
            if (sbn.key == externalAlarmSubKey) externalAlarmSubKey = null
            if (sbn.key == externalAlarmFrontKey) externalAlarmFrontKey = null
            syncExternalClockAlarm()
        }
        // Gone, so the same key posted again later is new again — whatever the switches say.
        seen.forget(sbn.key)
        val gone = android.os.SystemClock.elapsedRealtime()
        leftAt.entries.removeIf { gone - it.value > 30_000L }
        leftAt[sbn.key] = gone
        if (!ConfigStore(this).load().matchFrontNotifications) return
        BackNotices.removed(this, sbn.key)
        sendBroadcast(
            Intent(RearActivity.ACTION_NOTIFICATION_REMOVED).setPackage(packageName)
                .putExtra(RearActivity.EXTRA_NOTIFICATION_KEY, sbn.key),
        )
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        // FIRST, before anything can return: whether this key was posted before. The filters
        // below drop ongoing posts, and a player's first post after it pauses — the first one
        // not ongoing — must still be known as an update of something already seen.
        val seenBefore = seen.see(sbn.key)
        // HYPERBRIDGE (an app that turns other apps' notifications into island ones) posts a copy
        // of what the back already has from the app itself: Uber's ride came through it as a
        // notification in the list. Nothing of its own is news (the owner, 2026-11-13).
        if (sbn.packageName == BRIDGE) return
        if (sbn.packageName in CLOCK_PACKAGES || sbn.notification.extras.getBoolean("isOnlyShowOnSubScreen", false)) {
            maybeUpdateExternalTimer(sbn)
            maybeUpdateExternalAlarm(sbn)
        }
        val config = ConfigStore(this).load()

        // Ours would be a loop: the poll service's own ongoing notification is posted
        // continuously, and relaying it would put the panel's own readings back onto the
        // panel once a minute.
        if (sbn.packageName == packageName) return
        // Ongoing notifications are the state of something rather than an event — a
        // media player, a download, another app's foreground service. They are posted
        // and re-posted constantly and none of them is news.
        if (sbn.isOngoing) return
        if (!sbn.isClearable) return

        // GROUP SUMMARIES. This is the one that matters in practice.
        //
        // An app that can produce several related notifications posts each of them AND a
        // summary standing for the whole group — WhatsApp sends the message, then "2
        // messages from 2 chats" a moment later. Both are real notifications and the
        // summary arrives second, so it replaced the actual message on the wheel a split
        // second after it appeared: you saw who it was from just long enough to know you
        // had missed it.
        //
        // The summary is the one to drop. It carries a count where the child carries the
        // content, and the child is what someone glancing at the back of a phone wants.
        if (sbn.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY != 0) return

        // Categories that are never news either. Same reasoning as isOngoing, but these
        // are how an app DECLARES it rather than how the system infers it.
        when (sbn.notification.category) {
            android.app.Notification.CATEGORY_SERVICE,
            android.app.Notification.CATEGORY_PROGRESS,
            android.app.Notification.CATEGORY_TRANSPORT,
            -> return
        }

        val extras = sbn.notification.extras
        // Would the FRONT alert for this? The back wakes only if so — see NotificationAlert.
        // A paused player is the case that was seen: no longer ongoing, clearable, no
        // category, a song title for a headline — so it is told by its media session.
        val ranking = android.service.notification.NotificationListenerService.Ranking()
        val ranked = runCatching { currentRanking?.getRanking(sbn.key, ranking) }.getOrNull() == true
        val verdict = NotificationAlert.verdict(
            media = extras.containsKey(android.app.Notification.EXTRA_MEDIA_SESSION) ||
                sbn.notification.category == android.app.Notification.CATEGORY_TRANSPORT,
            importance = if (ranked) ranking.importance else null,
            matchesFilter = if (ranked) ranking.matchesInterruptionFilter() else null,
            onlyAlertOnce = sbn.notification.flags and android.app.Notification.FLAG_ONLY_ALERT_ONCE != 0,
            seenBefore = seenBefore,
        )
        if (verdict == NotificationAlert.Verdict.DROP) return
        if (sbn.packageName in config.mutedNotificationPackages) return
        val title = extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString()
        val text = extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString()
        val app = appLabel(sbn.packageName)
        if (title.isNullOrBlank() && text.isNullOrBlank()) return

        // The body only when it was asked for separately (and not per-app masked).
        val hideBody = !com.newrearui.launcher.data.NoticePrivacy.allowsBody(config, sbn.packageName)
        val body = if (hideBody) null else text

        // The same notification arrives more than once, and not rarely: a single post
        // measured TWO onNotificationPosted calls two milliseconds apart. The system
        // re-delivers on ranking changes and on any update to a notification already
        // showing, and neither is news — but the panel treated each as a fresh arrival
        // and turned the wheel, so every message replaced itself with a copy of itself
        // the instant it appeared.
        //
        // Keyed on the CONTENT rather than on sbn.key alone: an app that genuinely edits
        // a notification in place — a download percentage, a message being corrected —
        // keeps the same key, and that IS worth showing again.
        val fingerprint = "${sbn.key}\u0000$title\u0000$body"
        if (isDuplicatePost(fingerprint, SystemClock.elapsedRealtime())) {
            return
        }
        // The group's summary, under the headline. See cascade.
        //
        // A grouped app posts one notification per conversation plus a summary standing
        // for all of them. The summary cannot be the headline — it arrives second and
        // would replace the message you actually want — but it is the right thing to put
        // UNDER one, because saying how much more there is is what it was written for.
        val next = cascade(sbn)

        Log.i(TAG, "relaying from ${sbn.packageName}${if (next != null) " (+1 in group)" else ""}" +
            if (verdict == NotificationAlert.Verdict.CARD) " — a card only, the front would not alert for it" else "")

        // Not one the front would alert for: a card for a back somebody is already looking
        // at, and the panel drops it if the back is dark. No light, no lock, no settle.
        if (verdict == NotificationAlert.Verdict.CARD) {
            relay(app, sbn, title, body, next, config)
            return
        }

        // LIGHT THE PANEL FIRST, then tell it.
        //
        // The rear display dozes on its own, and a notification delivered to a sleeping
        // one is five seconds of strip animating in the dark followed by nothing to see.
        // Worse, the panel now DROPS what arrives while it is dark — deliberately, so
        // that waking it does not replay the night — so without this a notification while
        // it dozed was simply lost rather than merely unseen.
        //
        // The order matters and so does the pause. The panel decides whether to keep a
        // notice by asking its display whether there is a screen to show it on, and that
        // answer does not change the instant the keyevent is sent. A fifth of a second is
        // below noticing and comfortably past the state settling.
        val asked = android.os.SystemClock.elapsedRealtime()
        val bridge = runCatching { Graph.of(this).bridge }.getOrNull()
        val gen = relayGeneration
        executeRelay {
            if (gen != relayGeneration || relayDestroyed) return@executeRelay
            val woke = bridge?.wake("a notification") == true
            mainHandler.post {
                if (gen != relayGeneration || relayDestroyed) return@post
                if (woke) {
                    sendBroadcast(Intent(RearActivity.ACTION_LOCK).setPackage(packageName))
                }
                mainHandler.postDelayed({
                    if (gen != relayGeneration || relayDestroyed) return@postDelayed
                    val left = leftAt[sbn.key]
                    if (left != null && left >= asked) return@postDelayed
                    relay(app, sbn, title, body, next, config)
                }, WAKE_SETTLE_MS)
            }
        }
    }

    /** When each notification lately left the front (elapsedRealtime), by key: see the card's sending above. */
    private val leftAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun relay(
        app: String,
        sbn: StatusBarNotification,
        title: String?,
        body: String?,
        next: Pair<String, String>?,
        config: com.newrearui.launcher.data.PanelConfig,
    ) {
        val itemKey = "${sbn.key}\u0000${title.orEmpty()}\u0000${body.orEmpty()}"
        BackNotices.posted(
            this,
            com.newrearui.launcher.rear.NoticeShade.Item(itemKey, sbn.packageName, app, title.orEmpty(), body.orEmpty()),
            // In always-on with its own notification icons, no banner over the back: the icon says it.
            quiet = BackNotices.panelAod && config.aodNoticesQuiet,
        )
        sendBroadcast(
            Intent(RearActivity.ACTION_NOTIFICATION)
                .setPackage(packageName)
                .putExtra(RearActivity.EXTRA_NOTIFICATION_APP, app)
                // The package, not the icon itself. :rear can ask PackageManager for a
                // drawable; putting a Bitmap through a broadcast would copy it across
                // the process boundary on every notification for no gain.
                .putExtra(RearActivity.EXTRA_NOTIFICATION_PKG, sbn.packageName)
                // Distinct key per message content so 2+ notifications from the same app/chat stay separate.
                .putExtra(RearActivity.EXTRA_NOTIFICATION_KEY, itemKey)
                .putExtra(RearActivity.EXTRA_NOTIFICATION_TITLE, title.orEmpty())
                .putExtra(RearActivity.EXTRA_NOTIFICATION_TEXT, body.orEmpty())
                .putExtra(RearActivity.EXTRA_NOTIFICATION_MORE_TITLE, next?.first.orEmpty())
                .putExtra(
                    RearActivity.EXTRA_NOTIFICATION_MORE_TEXT,
                    // The second card's body obeys the same switch as the first's.
                    if (com.newrearui.launcher.data.NoticePrivacy.allowsBody(config, sbn.packageName)) next?.second.orEmpty() else "",
                ),
        )
    }

    /**
     * THIS ONE'S GROUP SUMMARY, or null.
     *
     * The second line under the headline used to be the newest OTHER message in the
     * group, which reads as a second notification and is the wrong thing entirely: two
     * unrelated messages stacked on a panel look like a list you are meant to read, and
     * the older of them is not news by the time you see it.
     *
     * What belongs there is the summary — the "2 messages from 2 chats" line the app
     * posts alongside its children. It says how much more there is without pretending to
     * be a second event, which is exactly the job of a line under a headline.
     *
     * The summary is still never relayed as a headline in its own right; see the
     * FLAG_GROUP_SUMMARY drop above, which exists because the summary arrives second and
     * replaced the actual message. Dropped as a headline, kept as a subtitle.
     *
     * Title and text stay separate so the panel can lay them out; flattening them here
     * would decide the design in the wrong place.
     */
    private fun cascade(sbn: StatusBarNotification): Pair<String, String>? {
        val group = sbn.notification.group ?: return null
        val active = runCatching { activeNotifications }.getOrNull() ?: return null
        return active
            .firstOrNull {
                it.notification.group == group &&
                    it.packageName == sbn.packageName &&
                    it.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY != 0
            }
            ?.let { summary ->
                val e = summary.notification.extras
                val h = e.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString()
                // EXTRA_TEXT first, then EXTRA_SUMMARY_TEXT: apps disagree about which
                // one carries the count, and a summary with neither is a summary worth
                // nothing to look at.
                val t = e.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString()
                    ?: e.getCharSequence(android.app.Notification.EXTRA_SUMMARY_TEXT)?.toString()
                if (h.isNullOrBlank() && t.isNullOrBlank()) null else (h.orEmpty() to t.orEmpty())
            }
    }

    /**
     * The app's human name, falling back to its package.
     *
     * A package name is not nothing — it identifies the sender — and showing
     * "com.whatsapp" beats showing a blank where an app should be.
     */
    private fun appLabel(pkg: String): String = runCatching {
        val pm = packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    /** Recent notifications relayed keyed by content fingerprint, bounded to handle interleaved re-deliveries. */
    private val recentPosts = LinkedHashMap<String, Long>(16, 0.75f, true)

    private fun isDuplicatePost(fingerprint: String, nowMs: Long): Boolean = synchronized(recentPosts) {
        val it = recentPosts.entries.iterator()
        while (it.hasNext()) {
            if (nowMs - it.next().value >= DEDUPE_MS) it.remove()
        }
        val prev = recentPosts[fingerprint]
        if (prev != null && nowMs - prev < DEDUPE_MS) return@synchronized true
        recentPosts[fingerprint] = nowMs
        if (recentPosts.size > 32) {
            recentPosts.entries.firstOrNull()?.let { recentPosts.remove(it.key) }
        }
        false
    }

    private fun handleExternalTimerCommand(command: String, pkg: String, key: String, actionIndex: Int) {
        val targetPkg = pkg.ifBlank { XIAOMI_CLOCK }
        if (targetPkg == XIAOMI_CLOCK) {
            val action = when (command) {
                RearActivity.TIMER_CMD_PAUSE -> "action.timer_pause"
                RearActivity.TIMER_CMD_RESUME -> "action.timer_continue"
                RearActivity.TIMER_CMD_CANCEL -> "action.timer_cancel"
                RearActivity.TIMER_CMD_DISMISS -> "action.timer_dismiss"
                else -> null
            }
            if (action != null) {
                runCatching {
                    sendBroadcast(Intent(action).setPackage(XIAOMI_CLOCK))
                    Log.i(TAG, "external timer broadcast: $action")
                }.onFailure { Log.w(TAG, "external timer broadcast failed: ${it.message}") }
            }
        }
        // Also dispatch the matching notification PendingIntent action cleanly (especially when dismissing a finished timer!).
        val isStop = command == RearActivity.TIMER_CMD_CANCEL || command == RearActivity.TIMER_CMD_DISMISS
        val frontKey = externalTimerFrontKey
        if (key.isNotEmpty() && actionIndex >= 0 && (targetPkg != XIAOMI_CLOCK || key == frontKey || isStop)) {
            press(key, actionIndex)
        } else if (isStop && !frontKey.isNullOrEmpty()) {
            val all = runCatching { activeNotifications?.toList().orEmpty() }.getOrDefault(emptyList())
            val frontSbn = all.firstOrNull { it.key == frontKey }
            val acts = frontSbn?.notification?.actions?.toList().orEmpty()
            val stopIdx = acts.indexOfFirst { a ->
                val t = a.title?.toString().orEmpty()
                t.contains("dismiss", true) || t.contains("stop", true) || t.contains("cancel", true) || t.contains("delete", true)
            }
            if (stopIdx >= 0) press(frontKey, stopIdx)
        }
        if (isStop) {
            mainHandler.postDelayed({ syncExternalClockTimer() }, 350L)
        }
    }

    private fun isSnoozeLabel(label: String): Boolean =
        label.contains("snooze", true) || label.contains("repeat", true) || label.contains("later", true)

    private fun isDismissLabel(label: String): Boolean =
        label.contains("dismiss", true) || label.contains("stop", true) ||
            label.contains("turn off", true) || label.contains("off", true) ||
            label.contains("close", true) || label.contains("cancel", true)

    private fun handleExternalAlarmCommand(
        command: String,
        pkg: String,
        alarmId: Int,
        isRepeat: Boolean,
        key: String,
        actionIndex: Int,
    ) {
        val targetPkg = pkg.ifBlank { XIAOMI_CLOCK }
        if (targetPkg == XIAOMI_CLOCK) {
            val action = when (command) {
                RearActivity.ALARM_CMD_SNOOZE -> "action.alarm_snooze_sub_back_screen"
                RearActivity.ALARM_CMD_DISMISS -> "action.alarm_dismiss_sub_back_screen"
                RearActivity.ALARM_CMD_CANCEL -> "action.alarm_cancel_sub_back_screen"
                else -> null
            }
            if (action != null) {
                runCatching {
                    sendBroadcast(
                        Intent(action)
                            .setPackage(XIAOMI_CLOCK)
                            .putExtra("alarmId", alarmId)
                            .putExtra("alarmIsRepeat", isRepeat),
                    )
                    Log.i(TAG, "external alarm broadcast: $action (id=$alarmId)")
                }.onFailure { Log.w(TAG, "external alarm broadcast failed: ${it.message}") }
            }
        }
        val all = runCatching { activeNotifications?.toList().orEmpty() }.getOrDefault(emptyList())
        var dispatched = false
        if (key.isNotEmpty()) {
            if (actionIndex >= 0) {
                press(key, actionIndex)
                dispatched = true
            } else {
                val subActs = all.firstOrNull { it.key == key }?.notification?.actions?.toList().orEmpty()
                val idx = subActs.indexOfFirst { a ->
                    val t = a.title?.toString().orEmpty()
                    if (command == RearActivity.ALARM_CMD_SNOOZE) isSnoozeLabel(t) else isDismissLabel(t)
                }
                if (idx >= 0) {
                    press(key, idx)
                    dispatched = true
                }
            }
        }
        val frontKey = externalAlarmFrontKey
        if (!frontKey.isNullOrEmpty() && (frontKey != key || !dispatched)) {
            val frontActs = all.firstOrNull { it.key == frontKey }?.notification?.actions?.toList().orEmpty()
            val idx = frontActs.indexOfFirst { a ->
                val t = a.title?.toString().orEmpty()
                if (command == RearActivity.ALARM_CMD_SNOOZE) isSnoozeLabel(t) else isDismissLabel(t)
            }
            if (idx >= 0) {
                press(frontKey, idx)
            }
        }
        mainHandler.postDelayed({ syncExternalClockAlarm() }, 350L)
    }

    private fun syncExternalClockAlarm() {
        val all = runCatching { activeNotifications?.toList().orEmpty() }.getOrDefault(emptyList())
        val sub = all.firstOrNull { parseSubScreenAlarm(it) != null }
        val front = all.firstOrNull { parseFrontClockAlarm(it) != null }
        externalAlarmSubKey = sub?.key
        externalAlarmFrontKey = front?.key
        val parsed = sub?.let(::parseSubScreenAlarm) ?: front?.let(::parseFrontClockAlarm)
        publishExternalAlarm(parsed ?: com.newrearui.launcher.rear.ExternalClockAlarm.INACTIVE)
    }

    private fun maybeUpdateExternalAlarm(sbn: StatusBarNotification) {
        val subAlarm = parseSubScreenAlarm(sbn)
        if (subAlarm != null) {
            externalAlarmSubKey = sbn.key
            publishExternalAlarm(subAlarm)
            return
        }
        if (sbn.key == externalAlarmSubKey) {
            externalAlarmSubKey = null
            syncExternalClockAlarm()
            return
        }
        val frontAlarm = parseFrontClockAlarm(sbn)
        if (frontAlarm != null) {
            externalAlarmFrontKey = sbn.key
            if (externalAlarmSubKey == null) publishExternalAlarm(frontAlarm)
            return
        }
        if (sbn.key == externalAlarmFrontKey) {
            externalAlarmFrontKey = null
            syncExternalClockAlarm()
        }
    }

    private fun parseSubScreenAlarm(sbn: StatusBarNotification): com.newrearui.launcher.rear.ExternalClockAlarm? {
        val n = sbn.notification
        if (!n.extras.getBoolean("isOnlyShowOnSubScreen", false)) return null
        val rawParam = n.extras.getString("miui.rear.param") ?: return null
        val title = n.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString().orEmpty()
        val acts = n.actions?.toList().orEmpty().map { it.title?.toString().orEmpty() }
        val snoozeIdx = acts.indexOfFirst { isSnoozeLabel(it) }
        val dismissIdx = acts.indexOfFirst { isDismissLabel(it) }
        return com.newrearui.launcher.rear.ExternalClockAlarm.fromRearParamJson(
            jsonStr = rawParam,
            pkg = sbn.packageName,
            key = sbn.key,
            fallbackLabel = title.ifBlank { "Alarm" },
            snoozeActionIndex = snoozeIdx,
            dismissActionIndex = dismissIdx,
        )
    }

    private fun parseFrontClockAlarm(sbn: StatusBarNotification): com.newrearui.launcher.rear.ExternalClockAlarm? {
        if (sbn.packageName !in CLOCK_PACKAGES) return null
        val n = sbn.notification
        if (n.extras.getBoolean("isOnlyShowOnSubScreen", false)) return null
        if (n.channelId?.contains("timer", ignoreCase = true) == true) return null
        val extras = n.extras
        val focus = runCatching { extras.getString(FOCUS_PARAM)?.let { org.json.JSONObject(it) } }.getOrNull()
        val focusBusiness = focus?.optJSONObject("param_v2")?.optString("business").orEmpty()
        val title = (focus?.optString("title").orEmpty().ifBlank { null }
            ?: extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString()).orEmpty()
        val text = (focus?.optString("content").orEmpty().ifBlank { null }
            ?: extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString()).orEmpty()
        val acts = n.actions?.toList().orEmpty().map { it.title?.toString().orEmpty() }
        val hasSnooze = acts.any { isSnoozeLabel(it) }
        val hasDismiss = acts.any { isDismissLabel(it) }
        val mentionsTimer = title.contains("timer", true) || text.contains("timer", true) ||
            title.contains("time's up", true) || focusBusiness.equals("timer", true)
        if (mentionsTimer && !hasSnooze) return null
        val hasUpcomingWord = title.contains("upcoming", true) || text.contains("upcoming", true)
        val isAlarmChannel = n.channelId?.contains("alarm", ignoreCase = true) == true
        val isAlarmNotif = focusBusiness.equals("alarm", true) ||
            hasSnooze ||
            (n.category == android.app.Notification.CATEGORY_ALARM && hasDismiss && !mentionsTimer) ||
            (hasUpcomingWord && !mentionsTimer) ||
            ((isAlarmChannel || title.contains("alarm", true)) && hasDismiss && !mentionsTimer)
        if (!isAlarmNotif) return null

        val snoozeIdx = acts.indexOfFirst { isSnoozeLabel(it) }
        val dismissIdx = acts.indexOfFirst { isDismissLabel(it) }
        val ringing = (n.category == android.app.Notification.CATEGORY_ALARM || hasSnooze) && !hasUpcomingWord
        val nowWall = System.currentTimeMillis()
        val triggerMs = n.`when`.takeIf { it > nowWall + 5_000L }
            ?: (if (!ringing) parseUpcomingClockMillis(title, nowWall) ?: parseUpcomingClockMillis(text, nowWall) else null)
            ?: (if (!ringing) nextRealClockAlarmWallMs(nowWall) else null)
            ?: if (ringing) nowWall else 0L
        return com.newrearui.launcher.rear.ExternalClockAlarm(
            active = true,
            ringing = ringing,
            triggerWallMs = triggerMs,
            label = text.ifBlank { title }.ifBlank { "Alarm" },
            alarmId = 0,
            isRepeat = false,
            pkg = sbn.packageName,
            key = sbn.key,
            snoozeActionIndex = snoozeIdx,
            dismissActionIndex = dismissIdx,
        )
    }

    private fun parseUpcomingClockMillis(raw: String, nowWallMs: Long): Long? {
        val m = Regex("""\b(\d{1,2}):(\d{2})(?:\s*([AaPp]\.?[Mm]\.?))?\b""").find(raw) ?: return null
        val h = m.groupValues[1].toIntOrNull() ?: return null
        val min = m.groupValues[2].toIntOrNull() ?: return null
        if (min !in 0..59) return null
        val ampm = m.groupValues[3].replace(".", "")
        val hour24 = if (ampm.isNotEmpty()) {
            if (h !in 1..12) return null
            if (ampm.equals("am", ignoreCase = true)) {
                if (h == 12) 0 else h
            } else {
                if (h == 12) 12 else h + 12
            }
        } else {
            if (h !in 0..23) return null
            h
        }
        val cal = java.util.Calendar.getInstance().apply {
            timeInMillis = nowWallMs
            set(java.util.Calendar.HOUR_OF_DAY, hour24)
            set(java.util.Calendar.MINUTE, min)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
            if (timeInMillis <= nowWallMs) add(java.util.Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    private fun nextRealClockAlarmWallMs(nowWallMs: Long): Long? {
        val am = runCatching { getSystemService(android.app.AlarmManager::class.java) }.getOrNull() ?: return null
        val next = runCatching { am.nextAlarmClock }.getOrNull() ?: return null
        val pkg = next.showIntent?.creatorPackage.orEmpty()
        if (!com.newrearui.launcher.rear.ExternalClockAlarm.isRealClockPackage(pkg)) return null
        return next.triggerTime.takeIf { it > nowWallMs }
    }

    private fun publishExternalAlarm(state: com.newrearui.launcher.rear.ExternalClockAlarm) {
        lastExternalAlarm = state
        sendBroadcast(
            Intent(RearActivity.ACTION_EXTERNAL_ALARM)
                .setPackage(packageName)
                .putExtra(RearActivity.EXTRA_ALARM_ACTIVE, state.active)
                .putExtra(RearActivity.EXTRA_ALARM_RINGING, state.ringing)
                .putExtra(RearActivity.EXTRA_ALARM_TIME_MS, state.triggerWallMs)
                .putExtra(RearActivity.EXTRA_ALARM_LABEL, state.label)
                .putExtra(RearActivity.EXTRA_ALARM_ID, state.alarmId)
                .putExtra(RearActivity.EXTRA_ALARM_REPEAT, state.isRepeat)
                .putExtra(RearActivity.EXTRA_ALARM_PKG, state.pkg)
                .putExtra(RearActivity.EXTRA_NOTIFICATION_KEY, state.key)
                .putExtra(RearActivity.EXTRA_ALARM_SNOOZE_ACT, state.snoozeActionIndex)
                .putExtra(RearActivity.EXTRA_ALARM_DISMISS_ACT, state.dismissActionIndex),
        )
    }

    private fun syncExternalClockTimer() {
        val all = runCatching { activeNotifications?.toList().orEmpty() }.getOrDefault(emptyList())
        val sub = all.firstOrNull { parseSubScreenTimer(it) != null }
        val front = all.firstOrNull { parseFrontClockTimer(it, null) != null }
        externalTimerSubKey = sub?.key
        externalTimerFrontKey = front?.key
        val parsed = sub?.let(::parseSubScreenTimer) ?: front?.let { parseFrontClockTimer(it, lastExternalTimer) }
        publishExternalTimer(parsed ?: com.newrearui.launcher.rear.ExternalClockTimer.INACTIVE)
    }

    private fun maybeUpdateExternalTimer(sbn: StatusBarNotification) {
        val subTimer = parseSubScreenTimer(sbn)
        if (subTimer != null) {
            externalTimerSubKey = sbn.key
            publishExternalTimer(subTimer)
            return
        }
        if (sbn.key == externalTimerSubKey) {
            externalTimerSubKey = null
            syncExternalClockTimer()
            return
        }
        val frontTimer = parseFrontClockTimer(sbn, lastExternalTimer)
        if (frontTimer != null) {
            externalTimerFrontKey = sbn.key
            if (externalTimerSubKey == null) publishExternalTimer(frontTimer)
            return
        }
        if (sbn.key == externalTimerFrontKey) {
            externalTimerFrontKey = null
            syncExternalClockTimer()
        }
    }

    private fun parseSubScreenTimer(sbn: StatusBarNotification): com.newrearui.launcher.rear.ExternalClockTimer? {
        val n = sbn.notification
        if (!n.extras.getBoolean("isOnlyShowOnSubScreen", false)) return null
        val rawParam = n.extras.getString("miui.rear.param") ?: return null
        val title = n.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString().orEmpty()
        val acts = n.actions?.toList().orEmpty().map { it.title?.toString().orEmpty() }
        val toggleIdx = acts.indexOfFirst { t ->
            t.contains("pause", true) || t.contains("resume", true) || t.contains("continue", true) || t.contains("start", true)
        }
        val stopIdx = acts.indexOfFirst { t ->
            t.contains("cancel", true) || t.contains("dismiss", true) || t.contains("stop", true) || t.contains("delete", true)
        }
        return com.newrearui.launcher.rear.ExternalClockTimer.fromRearParamJson(
            jsonStr = rawParam,
            pkg = sbn.packageName,
            key = sbn.key,
            nowWallMs = System.currentTimeMillis(),
            nowElapsedMs = SystemClock.elapsedRealtime(),
            fallbackTitle = title.ifBlank { "Timer" },
            toggleActionIndex = toggleIdx,
            stopActionIndex = stopIdx,
            previousTotalMs = if (lastExternalTimer.active) lastExternalTimer.totalMs else 0L,
        )
    }

    private fun parseFrontClockTimer(
        sbn: StatusBarNotification,
        prev: com.newrearui.launcher.rear.ExternalClockTimer?,
    ): com.newrearui.launcher.rear.ExternalClockTimer? {
        if (sbn.packageName !in CLOCK_PACKAGES) return null
        val n = sbn.notification
        if (n.extras.getBoolean("isOnlyShowOnSubScreen", false)) return null
        val extras = n.extras
        val focus = runCatching { extras.getString(FOCUS_PARAM)?.let { org.json.JSONObject(it) } }.getOrNull()
        val focusBusiness = focus?.optJSONObject("param_v2")?.optString("business").orEmpty()
        val title = (focus?.optString("title").orEmpty().ifBlank { null }
            ?: extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString()).orEmpty()
        val text = (focus?.optString("content").orEmpty().ifBlank { null }
            ?: extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString()).orEmpty()
        val acts = n.actions?.toList().orEmpty().map { it.title?.toString().orEmpty() }
        val hasSnooze = acts.any { it.contains("snooze", true) }
        if (n.category == android.app.Notification.CATEGORY_ALARM && (hasSnooze || focusBusiness == "alarm")) return null
        if (hasSnooze) return null

        val isCountdownChrono = extras.getBoolean(android.app.Notification.EXTRA_SHOW_CHRONOMETER, false) &&
            extras.getBoolean(android.app.Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false)
        val focusTimer = focus?.optJSONObject("param_v2")?.optJSONObject("highlightInfo")?.optJSONObject("timerInfo")
        val focusWhen = focusTimer?.optLong("timerWhen", 0L) ?: 0L
        val isFocusTimer = focusBusiness.equals("timer", ignoreCase = true) || focusWhen > 0L
        val mentionsTimer = title.contains("timer", true) || text.contains("timer", true) || title.contains("time's up", true)
        val looksLikeTimerByActs = acts.any {
            it.contains("pause", true) || it.contains("resume", true) || it.contains("add 1", true) ||
                (mentionsTimer && (it.contains("dismiss", true) || it.contains("stop", true)))
        }
        if (!isCountdownChrono && !isFocusTimer && !looksLikeTimerByActs && !(mentionsTimer && acts.isNotEmpty())) return null

        val toggleIdx = acts.indexOfFirst { t ->
            t.contains("pause", true) || t.contains("resume", true) || t.contains("continue", true)
        }
        val stopIdx = acts.indexOfFirst { t ->
            t.contains("cancel", true) || t.contains("dismiss", true) || t.contains("stop", true) || t.contains("delete", true)
        }
        val ringing = !isCountdownChrono && focusWhen <= 0L && (
            title.contains("time's up", true) || text.contains("time's up", true) ||
                title.contains("stopped", true) || text.contains("stopped", true) ||
                (toggleIdx < 0 && acts.any { it.contains("stop", true) || it.contains("dismiss", true) || it.contains("add 1", true) })
            )
        val running = !ringing && (
            isCountdownChrono || (focusTimer?.optInt("timerType", 0) ?: 0) < 0 ||
                acts.any { it.contains("pause", true) }
            )
        val parsedDigitsMs = parseMmSsMillis(title) ?: parseMmSsMillis(text) ?: 0L
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val whenTarget = if (isCountdownChrono && n.`when` > 0L) n.`when` else focusWhen
        return com.newrearui.launcher.rear.ExternalClockTimer.fromClockChronometer(
            whenMs = whenTarget,
            running = running,
            ringing = ringing,
            nowWallMs = nowWall,
            nowElapsedMs = nowElapsed,
            label = if (parseMmSsMillis(title) != null) text.ifBlank { "Timer" } else title.ifBlank { "Timer" },
            alertTitle = if (title.contains("stopped", true) || title.isBlank()) "Time's up" else title,
            pkg = sbn.packageName,
            key = sbn.key,
            pausedRemainingFallbackMs = parsedDigitsMs.takeIf { it > 0L }
                ?: prev?.takeIf { it.active }?.remainingMs(nowElapsed)
                ?: 0L,
            previousTotalMs = prev?.takeIf { it.active }?.totalMs ?: 0L,
            toggleActionIndex = toggleIdx,
            stopActionIndex = stopIdx,
        )
    }

    private fun parseMmSsMillis(raw: String): Long? {
        val m = Regex("""(\d{1,2}):(\d{2})(?::(\d{2}))?""").find(raw) ?: return null
        val p1 = m.groupValues[1].toLongOrNull() ?: return null
        val p2 = m.groupValues[2].toLongOrNull() ?: return null
        val p3 = m.groupValues.getOrNull(3)?.takeIf { it.isNotEmpty() }?.toLongOrNull()
        val secs = if (p3 != null) p1 * 3600L + p2 * 60L + p3 else p1 * 60L + p2
        return secs * 1000L
    }

    private fun publishExternalTimer(state: com.newrearui.launcher.rear.ExternalClockTimer) {
        lastExternalTimer = state
        sendBroadcast(
            Intent(RearActivity.ACTION_EXTERNAL_TIMER)
                .setPackage(packageName)
                .putExtra(RearActivity.EXTRA_TIMER_ACTIVE, state.active)
                .putExtra(RearActivity.EXTRA_TIMER_RUNNING, state.running)
                .putExtra(RearActivity.EXTRA_TIMER_RINGING, state.ringing)
                .putExtra(RearActivity.EXTRA_TIMER_END_ELAPSED, state.endElapsedMs)
                .putExtra(RearActivity.EXTRA_TIMER_PAUSED_REM, state.pausedRemainingMs)
                .putExtra(RearActivity.EXTRA_TIMER_TOTAL, state.totalMs)
                .putExtra(RearActivity.EXTRA_TIMER_LABEL, state.label)
                .putExtra(RearActivity.EXTRA_TIMER_ALERT_TITLE, state.alertTitle)
                .putExtra(RearActivity.EXTRA_TIMER_PKG, state.pkg)
                .putExtra(RearActivity.EXTRA_NOTIFICATION_KEY, state.key)
                .putExtra(RearActivity.EXTRA_TIMER_ACTION_INDEX, state.toggleActionIndex)
                .putExtra(RearActivity.EXTRA_TIMER_STOP_ACTION_INDEX, state.stopActionIndex),
        )
    }

    private companion object {
        private const val XIAOMI_CLOCK = "com.android.deskclock"
        private val CLOCK_PACKAGES = setOf(
            "com.android.deskclock",
            "com.google.android.deskclock",
            "com.miui.clock",
        )
        /** HyperBridge: it posts copies of other apps' notifications, as island ones. */
        private const val BRIDGE = "com.d4viddf.hyperbridge"
        private const val FOCUS_PARAM = "miui.focus.param"

        /**
         * How long the wake is given before the notice is sent.
         *
         * The panel asks its display whether it is on, and that does not become true the
         * moment the keyevent is sent. Below noticing, comfortably past the settle.
         */
        const val WAKE_SETTLE_MS = 200L

        const val TAG = "NewRearUiNotif"

        const val DEBUG_UNBIND = "com.newrearui.launcher.DEBUG_UNBIND"

        /**
         * How long an identical notification is treated as the same one.
         *
         * Generous. The duplicates measured were milliseconds apart, but the cost of
         * being wrong in this direction is a repeat that is silently dropped, and the
         * cost in the other is the panel flickering as a message replaces itself.
         */
        const val DEDUPE_MS = 3_000L

    }
}
