package dev.kb896.aiusage.service

import android.content.Intent
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import dev.kb896.aiusage.data.ConfigStore
import dev.kb896.aiusage.rear.LiveActivities
import dev.kb896.aiusage.rear.RearActivity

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
        androidx.core.content.ContextCompat.registerReceiver(
            this, matching,
            android.content.IntentFilter().apply {
                addAction(RearActivity.ACTION_DISMISS_NOTIFICATION)
                addAction(RearActivity.ACTION_NOTIFICATIONS_SYNC)
                addAction(RearActivity.ACTION_LIVE_ACTION)
            },
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        matchingRegistered = true
        // Debug builds only: `adb shell am broadcast -a dev.kb896.aiusage.DEBUG_UNBIND -p <pkg>`
        // drops the binding with access still granted — the state HyperOS left the release
        // in — so RelayWatch's rebind can be watched doing its job.
        if (dev.kb896.aiusage.BuildConfig.DEBUG && !debugRegistered) {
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
            // The live activities already under way: the back is told of them now.
            if (ConfigStore(this).load().liveActivities) all.forEach { runCatching { live(it) } }
        }
        pruneOrphanLivePictures()
    }

    private fun pruneOrphanLivePictures() {
        runCatching {
            val keep = liveKeys.mapTo(HashSet()) { livePicture(it).name }
            filesDir.listFiles { _, name -> name.startsWith("live-") && name.endsWith(".png") }
                ?.forEach { if (it.name !in keep) it.delete() }
        }
    }

    /** The notifications now showing as live activities, by key: so one that stops being live, or goes, is taken off the back. */
    private val liveKeys = java.util.Collections.synchronizedSet(HashSet<String>())

    /** Whether each phone app's call is on the speaker, as its back-screen notification last said. */
    private val callSpeaker = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    /** Each ringing call's answering action, by its key; and the calls answered from the back, until they are under way. */
    private val callAnswers = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val answeredHere = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** The ringing calls silenced from the back: their button is gone. */
    private val silenced = java.util.Collections.synchronizedSet(HashSet<String>())

    /** The alarms and calls that took the back, and whether it was dark when each did. */
    private val urgentWasDark = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** The apps with a HyperOS focus notification up, and its key: their other notifications are not live beside it. */
    private val focusKeys = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun livePicture(key: String) = java.io.File(filesDir, "live-" + Integer.toHexString(key.hashCode()) + ".png")

    /**
     * [sbn] to the back as a live activity, if it is one (LiveActivities.isLive): its words, its
     * progress, its timer, and its picture — the notification's large icon, a turn's arrow in
     * a navigation — written to a file the panel reads. One that was live and no longer is, is
     * taken off.
     */
    private fun live(sbn: StatusBarNotification): Boolean {
        if (sbn.packageName == BRIDGE) return false
        LiveDump.dump(this, sbn)
        val n = sbn.notification
        // XIAOMI'S OWN NOTIFICATIONS FOR ITS OWN BACK SCREEN (a call's, an alarm's: tagged for the
        // "sub screen" only, nothing on the front) are not cards: the same call has its real
        // notification beside it, and the two stood as two cards. What this one does say is
        // whether the call's speaker is on, which the real one does not.
        if (n.extras.getBoolean("isOnlyShowOnSubScreen", false)) {
            val rear = runCatching { n.extras.getString("miui.rear.param")?.let { org.json.JSONObject(it) } }.getOrNull()
            val speaker = rear?.optJSONObject("maml_config")?.takeIf { rear.optString("business") == "incall" }?.optInt("speaker", -1) ?: -1
            if (speaker >= 0 && callSpeaker.put(sbn.packageName, speaker == 1) != (speaker == 1)) {
                // Its call's card says so now.
                runCatching { activeNotifications?.filter { it.packageName == sbn.packageName && it.key in liveKeys }?.forEach { live(it) } }
            }
            return false
        }
        // Uber's ride says what it is only in a drawing of its own: see UberLive.
        val uber = if (UberLive.isRide(sbn.packageName, n.channelId)) UberLive.read(this, n) else null
        val extras = n.extras
        // HYPEROS'S OWN LIVE NOTIFICATIONS ("focus", the island at the top of the front). An app
        // written for it — Amap — posts the turn and its arrow as a second notification that is
        // NOT ongoing, described in a string of JSON, beside a plain ongoing one that only says
        // it is navigating; going by Android's signs alone the back showed the plain one (the
        // owner, 2026-11-12). The focus one is live by being one, and stands for its app's rest.
        val focus = runCatching { extras.getString(FOCUS_PARAM)?.let { org.json.JSONObject(it) } }.getOrNull()
        val title = (focus?.optString("title").orEmpty().ifBlank { null }
            ?: extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString()).orEmpty()
        // A CALL, as Android's own call notification says it: coming in, or under way.
        val callType = if (n.category == android.app.Notification.CATEGORY_CALL) extras.getInt("android.callType", 0) else 0
        val call = callType == 1 || callType == 2
        val text = (null as String?
            ?: focus?.optString("content").orEmpty().ifBlank { null }
            ?: uber?.car?.ifBlank { null }
            ?: (extras.getCharSequence(android.app.Notification.EXTRA_TEXT)
                ?: extras.getCharSequence(android.app.Notification.EXTRA_SUB_TEXT))?.toString()).orEmpty()
        val max = extras.getInt(android.app.Notification.EXTRA_PROGRESS_MAX, 0)
        val indeterminate = extras.getBoolean(android.app.Notification.EXTRA_PROGRESS_INDETERMINATE, false)
        val timer = extras.getBoolean(android.app.Notification.EXTRA_SHOW_CHRONOMETER, false) && n.`when` > 0L
        // A focus notification's own timer (an alarm snoozed: counting down to when it rings again).
        val focusTimer = focus?.optJSONObject("param_v2")?.optJSONObject("highlightInfo")?.optJSONObject("timerInfo")
        val focusTimerWhen = focusTimer?.optLong("timerWhen", 0L) ?: 0L
        val isLive = LiveActivities.isLive(
            ongoing = sbn.isOngoing,
            category = n.category,
            hasProgress = max > 0 || indeterminate,
            timer = timer || focusTimerWhen > 0L,
            media = extras.containsKey(android.app.Notification.EXTRA_MEDIA_SESSION) ||
                n.category == android.app.Notification.CATEGORY_TRANSPORT,
            own = LiveActivities.ours(sbn.packageName, packageName),
            // Android 16's FLAG_PROMOTED_ONGOING: the system's own "this is a live update".
            promoted = n.flags and 0x00040000 != 0 || focus != null || uber != null,
            hasWords = title.isNotBlank() || text.isNotBlank(),
        ) && (focus != null || focusKeys[sbn.packageName].let { it == null || it == sbn.key })
        if (!isLive) {
            if (liveKeys.remove(sbn.key)) sendBroadcast(
                Intent(RearActivity.ACTION_LIVE_REMOVED).setPackage(packageName)
                    .putExtra(RearActivity.EXTRA_NOTIFICATION_KEY, sbn.key),
            )
            return false
        }
        if (focus != null) {
            focusKeys[sbn.packageName] = sbn.key
            // Its app's plain one, if that got to the back first, gives way.
            for (key in liveKeys.toList()) {
                if (key == sbn.key || key.split('|').getOrNull(1) != sbn.packageName) continue
                liveKeys.remove(key)
                sendBroadcast(
                    Intent(RearActivity.ACTION_LIVE_REMOVED).setPackage(packageName)
                        .putExtra(RearActivity.EXTRA_NOTIFICATION_KEY, key),
                )
            }
        }
        val fresh = liveKeys.add(sbn.key)
        val all = n.actions?.toList().orEmpty()
        val titles = all.map { it.title?.toString().orEmpty() }
        val typed = all.map { !it.remoteInputs.isNullOrEmpty() }
        val callButtons = if (call) LiveActivities.callButtons(titles, typed, incoming = callType == 1, xiaomi = sbn.packageName == XIAOMI_CALLS) else null
        val buttons = callButtons?.let { listOfNotNull(it.left.takeIf { i -> i >= 0 }, it.right) }
            ?: LiveActivities.buttons(titles, typed)
        if (callButtons != null) {
            callAnswers[sbn.key] = if (callType == 1) callButtons.right else -1
            // ANSWERED ON THE BACK, IT IS ON THE SPEAKER (the owner, 2026-11-15): the phone is
            // face down or held away, not at an ear. Once, as the call comes to be under way.
            if (callType == 2 && callButtons.side >= 0 && answeredHere.remove(sbn.key) != null) {
                // A moment after, and only if it still offers the speaker: pressed the instant the
                // call was answered it was not taken (measured 2026-11-16: pressed 6 ms after, and
                // the button still said Speaker half a minute on).
                val key = sbn.key; val pkg = sbn.packageName
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    runCatching {
                        val now = activeNotifications?.firstOrNull { it.key == key } ?: return@runCatching
                        val acts = now.notification.actions?.toList().orEmpty()
                        val b = LiveActivities.callButtons(acts.map { it.title?.toString().orEmpty() }, acts.map { !it.remoteInputs.isNullOrEmpty() }, incoming = false, xiaomi = pkg == XIAOMI_CALLS)
                        val side = b?.side ?: -1
                        if (side >= 0 && callSpeaker[pkg] != true && LiveActivities.saysSpeaker(acts[side].title?.toString().orEmpty())) {
                            Log.i(TAG, "a call answered on the back: its speaker on")
                            press(key, side)
                        }
                    }
                }, SPEAKER_AFTER_ANSWER_MS)
            }
        }
        // An alarm ringing (HyperOS's clock says so in its focus notification; others by category).
        val alarm = n.category == android.app.Notification.CATEGORY_ALARM ||
            focus?.optJSONObject("param_v2")?.optString("business") == "alarm"
        val slide = if (callButtons != null) (if (callButtons.left >= 0) 0 to 1 else -1 to 0)
        else LiveActivities.slide(buttons.map { all[it].title?.toString().orEmpty() }, alarm)
        // AN ALARM RINGING OR A CALL COMING IN TAKES THE BACK (the owner, 2026-11-16): lit if it
        // was dark, and on its card — not in a pocket, where nothing lights it. A call is one
        // coming in, as Android's call notification says (HyperOS's asks for no full screen).
        val urgent = alarm || callType == 1
        val bridge = if (urgent) runCatching { Graph.of(this).bridge }.getOrNull() else null
        val takes = urgent && bridge != null && !bridge.isPocketed()
        if (takes && fresh) urgentWasDark[sbn.key] = bridge?.wake(if (alarm) "an alarm" else "a call") == true
        // A focus notification's picture is in a bundle of its own, named by the JSON: the one
        // for always-on (white, on black) before the island's.
        val focusIcon = focus?.let { f ->
            val pics = runCatching { extras.getBundle(FOCUS_PICS) }.getOrNull()
            sequenceOf("aodPic", "tickerPicDark", "tickerPic").map { f.optString(it) }.filter { it.isNotBlank() }
                .mapNotNull { name ->
                    @Suppress("DEPRECATION")
                    when (val pic = runCatching { pics?.get(name) }.getOrNull()) {
                        is android.graphics.drawable.Icon -> pic
                        is android.graphics.Bitmap -> android.graphics.drawable.Icon.createWithBitmap(pic)
                        else -> null
                    }
                }.firstOrNull()
        }
        val picture = writeIcon(focusIcon ?: uber?.picture ?: n.getLargeIcon(), livePicture(sbn.key), whiten = uber == null)
        // Android 16's ProgressStyle: the progress in stretches, each with a colour (Maps: the
        // route by its traffic), and a picture that rides its head. Read by their names in the
        // extras, so this builds and runs where the class is not there.
        val segments = runCatching {
            extras.getParcelableArrayList("android.progressSegments", android.os.Bundle::class.java).orEmpty()
        }.getOrDefault(emptyList())
        val lengths = IntArray(segments.size) { segments[it].getInt("length", 0) }
        val colors = IntArray(segments.size) { segments[it].getInt("colorInt", 0) }
        val tracker = runCatching {
            writeIcon(
                uber?.tracker ?: extras.getParcelable("android.progressTrackerIcon", android.graphics.drawable.Icon::class.java),
                java.io.File(filesDir, "live-" + Integer.toHexString(sbn.key.hashCode()) + "-t.png"), whiten = false,
            )
        }.getOrDefault("")
        val quiet = callType == 1 && sbn.key !in silenced
        // The dialler: the screen that answers "dial a number", its icon and its name.
        val dialler = if (call && sbn.packageName == XIAOMI_CALLS) runCatching {
            packageManager.resolveActivity(Intent(Intent.ACTION_DIAL), 0)?.activityInfo
        }.getOrNull() else null
        val callApp = dialler?.let { android.content.ComponentName(it.packageName, it.name).flattenToString() }
        val callName = dialler?.let { runCatching { it.loadLabel(packageManager).toString() }.getOrNull() }
        sendBroadcast(
            Intent(RearActivity.ACTION_LIVE).setPackage(packageName)
                .putExtra(RearActivity.EXTRA_NOTIFICATION_KEY, sbn.key)
                .putExtra(RearActivity.EXTRA_NOTIFICATION_PKG, sbn.packageName)
                // A call's icon and name are the phone app's: the part of it that posts the call
                // (HyperOS's in-call screen) has neither to show.
                .putExtra(RearActivity.EXTRA_NOTIFICATION_APP, callName ?: appLabel(sbn.packageName))
                .putExtra(RearActivity.EXTRA_LIVE_ICON_PKG, callApp.orEmpty())
                .putExtra(RearActivity.EXTRA_NOTIFICATION_TITLE, title)
                .putExtra(RearActivity.EXTRA_NOTIFICATION_TEXT, text)
                .putExtra(RearActivity.EXTRA_LIVE_PROGRESS, if (max > 0) extras.getInt(android.app.Notification.EXTRA_PROGRESS, 0).toFloat() / max else uber?.progress ?: -1f)
                .putExtra(RearActivity.EXTRA_LIVE_INDETERMINATE, indeterminate || uber?.searching == true && uber.progress < 0f)
                .putExtra(RearActivity.EXTRA_LIVE_TIMER, if (timer) n.`when` else focusTimerWhen)
                .putExtra(RearActivity.EXTRA_LIVE_COUNT_DOWN, if (timer) extras.getBoolean(android.app.Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false) else (focusTimer?.optInt("timerType", 0) ?: 0) < 0)
                .putExtra(RearActivity.EXTRA_LIVE_PICTURE, picture)
                .putExtra(RearActivity.EXTRA_LIVE_SEG_LENGTHS, lengths)
                .putExtra(RearActivity.EXTRA_LIVE_SEG_COLORS, colors)
                .putExtra(RearActivity.EXTRA_LIVE_TRACKER, tracker)
                // A call with no colour of its own is green, as a call is everywhere — not whatever
                // its app's icon comes to, or grey where that cannot be had.
                .putExtra(RearActivity.EXTRA_LIVE_COLOR, if (call && n.color == 0) CALL_GREEN else n.color)
                .putExtra(RearActivity.EXTRA_LIVE_ACTIONS, buttons.map { all[it].title?.toString().orEmpty() }.toTypedArray())
                .putExtra(RearActivity.EXTRA_LIVE_ACTION_IDS, buttons.toIntArray())
                .putExtra(RearActivity.EXTRA_LIVE_ALARM, alarm)
                // BESIDE A RINGING CALL'S SLIDER, A CROSS: QUIET. Not the phone app's "Dismiss", which
                // hangs the call up (the owner, 2026-11-16): the ring and the vibration stop and the
                // call goes on coming in, to be answered or declined still. Gone once pressed. Under
                // way, the speaker stands there.
                .putExtra(RearActivity.EXTRA_LIVE_SIDE_ACTION, if (quiet) LiveActivities.SILENCE else callButtons?.side ?: -1)
                // A call's ends: declining and hanging up red, answering green.
                .putExtra(RearActivity.EXTRA_LIVE_SLIDE_TINTS, when (callType) {
                    1 -> intArrayOf(CALL_RED, CALL_ANSWER)
                    2 -> intArrayOf(0, CALL_RED)
                    else -> intArrayOf(0, 0)
                })
                .putExtra(RearActivity.EXTRA_LIVE_SIDE_KIND, if (quiet) LiveActivities.SIDE_CLOSE else LiveActivities.SIDE_SPEAKER)
                // On, by the back-screen notification's word, or by the button's own: HyperOS's
                // says "Earpiece" while the speaker is on.
                .putExtra(RearActivity.EXTRA_LIVE_SIDE_ON, !quiet && (callSpeaker[sbn.packageName] == true ||
                    (callButtons != null && callButtons.side >= 0 && !LiveActivities.saysSpeaker(titles[callButtons.side]))))
                .putExtra(RearActivity.EXTRA_LIVE_URGENT, takes)
                .putExtra(RearActivity.EXTRA_LIVE_WAS_DARK, urgentWasDark[sbn.key] == true)
                .apply { slide?.let { putExtra(RearActivity.EXTRA_LIVE_SLIDE, intArrayOf(buttons.getOrElse(it.first) { -1 }, buttons[it.second])) } },
        )
        return true
    }

    /**
     * [icon] drawn into [file] for the panel to read; its path, or empty for none. [whiten]: one
     * that is all dark — a turn's arrow, drawn black for the light card the system shows it on —
     * is made white, for the dark card it goes on here.
     */
    private fun writeIcon(icon: android.graphics.drawable.Icon?, file: java.io.File, whiten: Boolean): String = runCatching {
        val d = icon?.loadDrawable(this) ?: return ""
        // IN ITS OWN SHAPE, its longer side this many pixels: drawn into a square, Bolt's car —
        // wider than it is tall — came out squeezed, "a bit like a clown car" (the owner, 2026-11-12).
        val iw = d.intrinsicWidth; val ih = d.intrinsicHeight
        // At its own size where that is bigger (a photograph, shown at it), and no bigger than four times.
        val side = maxOf(iw, ih).coerceIn(LIVE_PICTURE_PX, LIVE_PICTURE_PX * 4)
        val (px, py) = when {
            iw <= 0 || ih <= 0 -> LIVE_PICTURE_PX to LIVE_PICTURE_PX
            iw >= ih -> side to maxOf(1, Math.round(side * ih / iw.toFloat()))
            else -> maxOf(1, Math.round(side * iw / ih.toFloat())) to side
        }
        val bmp = android.graphics.Bitmap.createBitmap(px, py, android.graphics.Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, px, py)
        d.draw(android.graphics.Canvas(bmp))
        if (whiten) {
            val pixels = IntArray(px * py)
            bmp.getPixels(pixels, 0, px, 0, 0, px, py)
            var light = 0L; var solid = 0L
            for (p in pixels) {
                val a = p ushr 24
                if (a < 40) continue
                solid++
                light += maxOf(p shr 16 and 0xFF, p shr 8 and 0xFF, p and 0xFF)
            }
            if (solid > 0 && light / solid < 48) {
                for (i in pixels.indices) pixels[i] = (pixels[i] and 0xFF000000.toInt()) or 0x00FFFFFF
                bmp.setPixels(pixels, 0, px, 0, 0, px, py)
            }
        }
        val tmp = java.io.File(file.path + ".tmp")
        tmp.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        tmp.renameTo(file)
        file.path
    }.getOrDefault("")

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

    override fun onListenerDisconnected() {
        RelayWatch.connected = false
        mainHandler.removeCallbacksAndMessages(null)
        if (matchingRegistered) runCatching { unregisterReceiver(matching) }
        matchingRegistered = false
        if (debugRegistered) runCatching { unregisterReceiver(debugUnbind) }
        debugRegistered = false
        liveKeys.clear()
        urgentWasDark.clear()
        callAnswers.clear()
        answeredHere.clear()
        silenced.clear()
        focusKeys.clear()
        leftAt.clear()
    }

    // ---- matching the front (PanelConfig.matchFrontNotifications) ----

    private var matchingRegistered = false

    private val matching = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            // A button on a live activity's card: whatever "matching the front" is set to.
            if (intent.action == RearActivity.ACTION_LIVE_ACTION) {
                press(intent.getStringExtra(RearActivity.EXTRA_NOTIFICATION_KEY).orEmpty(), intent.getIntExtra(RearActivity.EXTRA_LIVE_ACTION, -1))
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
                RearActivity.ACTION_NOTIFICATIONS_SYNC -> sendActive()
            }
        }
    }

    /**
     * A button pressed on the back: the notification's own action, sent as the front's shade
     * would send it. One that opens something opens it on the front.
     */
    private fun press(key: String, index: Int) {
        runCatching {
            val sbn = activeNotifications?.firstOrNull { it.key == key } ?: run { Log.w(TAG, "live action $index: its notification is gone"); return }
            if (index == LiveActivities.SILENCE) {
                Log.i(TAG, "live action: a ringing call silenced")
                if (Graph.of(this).bridge.silenceRinger()) { silenced.add(key); live(sbn) }
                return
            }
            // A CALL'S SPEAKER, AS THE NOTIFICATION HAS IT NOW, not as the card was last told: the
            // phone app moves and renames it between its updates, and the card's number for it
            // can be one update old.
            var at = index
            val acts = sbn.notification.actions?.toList().orEmpty()
            if (sbn.notification.category == android.app.Notification.CATEGORY_CALL && sbn.notification.extras.getInt("android.callType", 0) == 2 && index > 0) {
                val b = LiveActivities.callButtons(acts.map { it.title?.toString().orEmpty() }, acts.map { !it.remoteInputs.isNullOrEmpty() }, incoming = false, xiaomi = sbn.packageName == XIAOMI_CALLS)
                if (b != null && b.side >= 0) at = b.side
            }
            val action = acts.getOrNull(at) ?: run { Log.w(TAG, "live action $index of ${sbn.packageName}: it has no such button now (${acts.size})"); return }
            val intent = action.actionIntent ?: run { Log.w(TAG, "live action ${action.title}: nothing to send"); return }
            Log.i(TAG, "live action ${action.title} of ${sbn.packageName}")
            if (callAnswers[key] == at) answeredHere[key] = android.os.SystemClock.elapsedRealtime()
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                val options = android.app.ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                intent.send(this, 0, null, null, null, null, options.toBundle())
            } else intent.send()
        }.onFailure { Log.w(TAG, "live action failed: ${it.message}") }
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
        urgentWasDark.remove(sbn.key)
        callAnswers.remove(sbn.key); answeredHere.remove(sbn.key); silenced.remove(sbn.key)
        if (sbn.notification.extras.getBoolean("isOnlyShowOnSubScreen", false)) callSpeaker.remove(sbn.packageName)
        // Gone, so the same key posted again later is new again — whatever the switches say.
        seen.forget(sbn.key)
        if (liveKeys.remove(sbn.key)) {
            sendBroadcast(
                Intent(RearActivity.ACTION_LIVE_REMOVED).setPackage(packageName)
                    .putExtra(RearActivity.EXTRA_NOTIFICATION_KEY, sbn.key),
            )
            runCatching { livePicture(sbn.key).delete() }
        }
        // Its focus notification gone, the app's plain ongoing one may be the live one again.
        if (focusKeys.remove(sbn.packageName, sbn.key) && ConfigStore(this).load().liveActivities) {
            runCatching { activeNotifications?.filter { it.packageName == sbn.packageName && it.key != sbn.key }?.forEach { live(it) } }
        }
        if (!ConfigStore(this).load().matchFrontNotifications) return
        val gone = android.os.SystemClock.elapsedRealtime()
        leftAt.entries.removeIf { gone - it.value > 30_000L }
        leftAt[sbn.key] = gone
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
        val config = ConfigStore(this).load()
        // A live activity is its own thing, with or without the notifications' list: most are
        // ongoing, which that list drops below.
        // And not also a notification on the back: a focus one is not ongoing, and is posted
        // again at every turn — each would have been news.
        if (config.liveActivities && live(sbn)) return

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
        val hideBody = !config.showNotificationText || sbn.packageName in config.privateNotificationPackages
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
        if (fingerprint == lastFingerprint && SystemClock.elapsedRealtime() - lastAt < DEDUPE_MS) {
            return
        }
        lastFingerprint = fingerprint
        lastAt = SystemClock.elapsedRealtime()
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
        val bridge = runCatching { Graph.of(this).bridge }.getOrNull()
        // A panel that was DARK a moment ago is a panel nobody was looking at, and a
        // phone nobody is looking at is very often in a pocket. Lock it, so the
        // notification does not arrive on a surface where a thigh can work the transport
        // buttons. If it was already lit, nothing changes: it was already there to be
        // touched, and seizing up in front of somebody using it would be the cure doing
        // the harm.
        if (bridge?.wake("a notification") == true) {
            sendBroadcast(Intent(RearActivity.ACTION_LOCK).setPackage(packageName))
        }
        // GONE BEFORE ITS CARD WAS SENT, IT HAS NO CARD. With its chat open on the front WhatsApp
        // posts a message's notification and takes it down a third of a second later (measured
        // 2026-11-22: enqueue 19:28:00.532, cancelled by the app .916). The removal reached the
        // back first, with nothing there to remove, and this card after it — to stay for good,
        // on the front there being nothing left to dismiss.
        val asked = android.os.SystemClock.elapsedRealtime()
        mainHandler.postDelayed({
            val left = leftAt[sbn.key]
            if (config.matchFrontNotifications && left != null && left >= asked) return@postDelayed
            relay(app, sbn, title, body, next, config)
        }, WAKE_SETTLE_MS)
    }

    /** When each notification lately left the front (elapsedRealtime), by key: see the card's sending above. */
    private val leftAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun relay(
        app: String,
        sbn: StatusBarNotification,
        title: String?,
        body: String?,
        next: Pair<String, String>?,
        config: dev.kb896.aiusage.data.PanelConfig,
    ) {
        val itemKey = "${sbn.key}\u0000${title.orEmpty()}\u0000${body.orEmpty()}"
        BackNotices.posted(
            this,
            dev.kb896.aiusage.rear.NoticeShade.Item(itemKey, sbn.packageName, app, title.orEmpty(), body.orEmpty()),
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
                    if (config.showNotificationText) next?.second.orEmpty() else "",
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

    /** The last thing relayed, and when — see the de-duplication above. */
    private var lastFingerprint: String? = null
    private var lastAt = 0L

    private companion object {
        /** HyperOS's focus notification: its description, a string of JSON, and its pictures by name. */
        /** HyperBridge: it posts copies of other apps' notifications, as island ones. */
        private const val BRIDGE = "com.d4viddf.hyperbridge"
        private const val FOCUS_PARAM = "miui.focus.param"
        /** HyperOS's own phone app: the one whose calls these are. */
        private const val XIAOMI_CALLS = "com.android.incallui"
        private const val SPEAKER_AFTER_ANSWER_MS = 900L
        private const val CALL_GREEN = 0xFF21A85B.toInt()
        /** The words under the knob: brighter than the ground's green, to be read through glass. */
        private const val CALL_ANSWER = 0xFF4BE07F.toInt()
        private const val CALL_RED = 0xFFFF5A52.toInt()
        private const val FOCUS_PICS = "miui.focus.pics"

        /** A live activity's picture, as it is written for the panel: this many pixels a side. */
        private const val LIVE_PICTURE_PX = 128
        /**
         * How long the wake is given before the notice is sent.
         *
         * The panel asks its display whether it is on, and that does not become true the
         * moment the keyevent is sent. Below noticing, comfortably past the settle.
         */
        const val WAKE_SETTLE_MS = 200L

        const val TAG = "AiUsageNotif"

        const val DEBUG_UNBIND = "dev.kb896.aiusage.DEBUG_UNBIND"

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
