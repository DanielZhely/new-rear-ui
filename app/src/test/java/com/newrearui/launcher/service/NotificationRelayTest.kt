package com.newrearui.launcher.service

import android.app.Application
import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.rear.RearActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNotificationListenerService

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [NotificationRelayTest.NullSnapshotShadow::class])
class NotificationRelayTest {

    /** A listener that has lost its binding cannot answer — different from an empty shade. */
    @Implements(NotificationListenerService::class)
    class NullSnapshotShadow : ShadowNotificationListenerService() {
        @Implementation
        public override fun getActiveNotifications(
            keys: Array<String>?,
            trim: Int,
        ): Array<StatusBarNotification>? = throw SecurityException("listener not connected")
    }
    private fun relay() = Robolectric.buildService(NotificationRelay::class.java).create().get()

    @Test fun `a stopwatch with a pause action is not a countdown`() {
        val service = relay()
        val n = Notification.Builder(service, "stopwatch")
            .setContentTitle("Stopwatch")
            .setUsesChronometer(true)
            .addAction(Notification.Action.Builder(null, "Pause", null).build())
            .build()
        val sbn = StatusBarNotification("com.android.deskclock", "com.android.deskclock", 2,
            null, 1000, 0, 0, n, android.os.Process.myUserHandle(), 0L)
        val parse = NotificationRelay::class.java.getDeclaredMethod(
            "parseFrontClockTimer", StatusBarNotification::class.java,
            com.newrearui.launcher.rear.ExternalClockTimer::class.java,
        ).apply { isAccessible = true }
        assertEquals(null, parse.invoke(service, sbn, null))
    }

    @Test fun `a private apps group summary cannot expose its body text`() {
        val service = relay()
        val notification = Notification.Builder(service, "audit").setContentTitle("Title").build()
        val sbn = StatusBarNotification(
            "audit.private",
            "audit.private",
            1,
            null,
            1000,
            0,
            0,
            notification,
            android.os.Process.myUserHandle(),
            0L,
        )
        val config = PanelConfig.DEFAULT.copy(
            showNotificationText = true,
            privateNotificationPackages = setOf("audit.private"),
        )
        val method = NotificationRelay::class.java.getDeclaredMethod(
            "relay",
            String::class.java,
            StatusBarNotification::class.java,
            String::class.java,
            String::class.java,
            Pair::class.java,
            PanelConfig::class.java,
        ).apply { isAccessible = true }
        method.invoke(service, "App", sbn, "Title", "Private body", "Summary" to "Private message", config)
        val sent = shadowOf(service.applicationContext as Application)
            .broadcastIntents
            .last { it.action == RearActivity.ACTION_NOTIFICATION }
        assertEquals("", sent.getStringExtra(RearActivity.EXTRA_NOTIFICATION_MORE_TEXT))
        assertEquals("", sent.getStringExtra(RearActivity.EXTRA_NOTIFICATION_TEXT))
        val key = sent.getStringExtra(RearActivity.EXTRA_NOTIFICATION_KEY)!!
        org.junit.Assert.assertTrue(com.newrearui.launcher.data.NoticeMatch.matches(key, sbn.key))
        org.junit.Assert.assertFalse(key.contains("Private body") || key.contains("Title"))
    }

    @Test fun `removal permits an identical immediate repost`() {
        val service = relay()
        val notification = Notification.Builder(service, "audit").setContentTitle("Title").build()
        val sbn = StatusBarNotification("audit", "audit", 1, null, 1000, 0, 0,
            notification, android.os.Process.myUserHandle(), 0L)
        val method = NotificationRelay::class.java.getDeclaredMethod(
            "isDuplicatePost", String::class.java, Long::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        fun duplicate() = method.invoke(service, sbn.key + '\u0000' + "Title", 500L)
        assertEquals(false, duplicate())
        assertEquals(true, duplicate())
        service.onNotificationRemoved(sbn)
        assertEquals(false, duplicate())
    }

    @Test fun `timer durations preserve all minutes and reject partial invalid timestamps`() {
        val service = relay()
        val method = NotificationRelay::class.java.getDeclaredMethod(
            "parseMmSsMillis", String::class.java,
        ).apply { isAccessible = true }
        fun parse(raw: String) = method.invoke(service, raw)
        assertEquals(7_205_000L, parse("120:05 left"))
        assertEquals(7_205_000L, parse("Timer 2:00:05"))
        assertEquals(0L, parse("00:00"))
        assertEquals(null, parse("1:60:00"))
        assertEquals(null, parse("10:99"))
        assertEquals(null, parse("5:04:077"))
    }

    @Test fun `unavailable notification snapshot keeps the clock cards while an empty one clears them`() {
        val service = relay()
        val app = service.applicationContext as Application
        val shadow = shadowOf(app)
        shadow.broadcastIntents.clear()
        // The default-argument call path: with no explicit snapshot, a listener that cannot
        // answer must not be read as "the shade is empty".
        for (name in listOf("syncExternalClockTimer", "syncExternalClockAlarm")) {
            val default = NotificationRelay::class.java.declaredMethods
                .first { it.name == "$name\$default" }.apply { isAccessible = true }
            default.invoke(null, service, null, 1, null)
        }
        assertTrue(
            "an unavailable snapshot published a clock state: " +
                shadow.broadcastIntents.map { it.action },
            shadow.broadcastIntents.none {
                it.action == RearActivity.ACTION_EXTERNAL_TIMER || it.action == RearActivity.ACTION_EXTERNAL_ALARM
            },
        )
        // An explicit empty list is a real empty shade, and still clears both cards.
        for (name in listOf("syncExternalClockTimer", "syncExternalClockAlarm")) {
            NotificationRelay::class.java.getDeclaredMethod(name, List::class.java)
                .apply { isAccessible = true }.invoke(service, emptyList<StatusBarNotification>())
        }
        val sent = shadow.broadcastIntents
        assertTrue(sent.any {
            it.action == RearActivity.ACTION_EXTERNAL_TIMER &&
                !it.getBooleanExtra(RearActivity.EXTRA_TIMER_ACTIVE, true)
        })
        assertTrue(sent.any {
            it.action == RearActivity.ACTION_EXTERNAL_ALARM &&
                !it.getBooleanExtra(RearActivity.EXTRA_ALARM_ACTIVE, true)
        })
    }
}
