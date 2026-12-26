package com.newrearui.launcher.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.newrearui.launcher.rear.NoticeShade
import com.newrearui.launcher.rear.RearActivity

/**
 * DEBUG BUILDS ONLY (declared in the debug manifest): a made-up notification on the back, for
 * filming, sent from adb. It goes through the same two doors as the Debug card's "Send fake
 * notifications": the panel's list and the shell's banner and pull-down.
 *
 *   adb shell am broadcast -a com.newrearui.launcher.dev.DEMO_NOTIFY -p com.newrearui.launcher.dev \
 *     --es app Messages --es pkg com.android.mms --es title Ana --es text 'See you at 8?'
 *   adb shell am broadcast -a com.newrearui.launcher.dev.DEMO_NOTIFY -p com.newrearui.launcher.dev --ez clear true
 *
 * Clearing empties the back's list only (the panel's saved one included); the front keeps its own.
 *
 * `pkg` only picks the icon. Guarded by android.permission.DUMP, which adb's shell holds.
 */
class DemoNotifyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.getBooleanExtra("clear", false)) {
            // The panel's list is the one list (BackNotices follows it): "nothing is on the
            // front" empties it, as Match the front notifications would — and everything, the
            // cards saved before cards had keys too, which that leaves (a real WhatsApp card
            // showed in a take, 2026-11-06).
            context.sendBroadcast(Intent(RearActivity.ACTION_NOTIFICATIONS_ACTIVE).setPackage(context.packageName)
                .putExtra(RearActivity.EXTRA_NOTIFICATION_KEYS, emptyArray<String>())
                .putExtra(RearActivity.EXTRA_NOTIFICATIONS_EVERYTHING, true))
            BackNotices.keys().forEach { BackNotices.removed(context, it) }
            return
        }
        val app = intent.getStringExtra("app") ?: "Messages"
        val pkg = intent.getStringExtra("pkg") ?: context.packageName
        val title = intent.getStringExtra("title").orEmpty()
        val text = intent.getStringExtra("text").orEmpty()
        val key = "demo:${System.currentTimeMillis()}"
        // WOKEN FOR, AS A REAL ONE IS (NotificationRelay): the back lit, locked if it was dark, and
        // the card a moment after, once the display says it is on. Without it a made-up one could
        // not rehearse the very case worth rehearsing, a notification arriving at a dark back.
        // --ez wake false: straight to the panel, as it used to go.
        if (intent.getBooleanExtra("wake", true)) {
            val app0 = context.applicationContext
            val bridge = runCatching { Graph.of(app0).bridge }.getOrNull()
            if (bridge?.wake("a made-up notification") == true) {
                app0.sendBroadcast(Intent(RearActivity.ACTION_LOCK).setPackage(app0.packageName))
            }
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                { send(app0, app, pkg, title, text, key) }, 200L, // NotificationRelay.WAKE_SETTLE_MS
            )
            return
        }
        send(context, app, pkg, title, text, key)
    }

    private fun send(context: Context, app: String, pkg: String, title: String, text: String, key: String) {
        context.sendBroadcast(Intent(RearActivity.ACTION_NOTIFICATION).setPackage(context.packageName)
            .putExtra(RearActivity.EXTRA_NOTIFICATION_APP, app)
            .putExtra(RearActivity.EXTRA_NOTIFICATION_PKG, pkg)
            .putExtra(RearActivity.EXTRA_NOTIFICATION_KEY, key)
            .putExtra(RearActivity.EXTRA_NOTIFICATION_TITLE, title)
            .putExtra(RearActivity.EXTRA_NOTIFICATION_TEXT, text))
        // As a real one is (NotificationRelay.relay): no banner where always-on shows its own icons.
        val config = com.newrearui.launcher.data.ConfigStore(context).load()
        BackNotices.posted(
            context, NoticeShade.Item(key, pkg, app, title, text),
            quiet = BackNotices.panelAod && config.aodNoticesQuiet,
        )
    }
}
