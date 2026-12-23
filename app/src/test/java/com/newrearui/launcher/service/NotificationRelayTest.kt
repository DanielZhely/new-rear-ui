package com.newrearui.launcher.service

import android.app.Application
import android.app.Notification
import android.service.notification.StatusBarNotification
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.rear.RearActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationRelayTest {
    private fun relay() = Robolectric.buildService(NotificationRelay::class.java).create().get()
    private fun picture(service: NotificationRelay, key: String): File =
        NotificationRelay::class.java.getDeclaredMethod("livePicture", String::class.java).apply { isAccessible = true }.invoke(service, key) as File

    @Test fun `distinct live notification keys cannot overwrite each others pictures`() {
        val service = relay()
        val a = "0|audit.app|0|Aa|1000"; val b = "0|audit.app|0|BB|1000"
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(picture(service, a), picture(service, b))
    }

    @Test fun `reconnect pruning keeps both pictures for an active progress notification`() {
        val service = relay()
        @Suppress("UNCHECKED_CAST")
        val live = NotificationRelay::class.java.getDeclaredField("liveKeys").apply { isAccessible = true }.get(service) as MutableSet<String>
        live.add("active")
        val main = picture(service, "active").apply { writeText("picture") }
        val tracker = File(main.path.removeSuffix(".png") + "-t.png").apply { writeText("tracker") }
        val orphan = File(service.filesDir, "live-orphan.png").apply { writeText("old") }
        NotificationRelay::class.java.getDeclaredMethod("pruneOrphanLivePictures").apply { isAccessible = true }.invoke(service)
        assertTrue(main.exists()); assertTrue("active tracker was deleted", tracker.exists())
        assertFalse(orphan.exists())
    }

    @Test fun `a private apps group summary cannot expose its body text`() {
        val service = relay()
        val notification = Notification.Builder(service, "audit").setContentTitle("Title").build()
        val sbn = StatusBarNotification("audit.private", "audit.private", 1, null, 1000, 0, 0, notification, android.os.Process.myUserHandle(), 0L)
        val config = PanelConfig.DEFAULT.copy(showNotificationText = true, privateNotificationPackages = setOf("audit.private"))
        val method = NotificationRelay::class.java.getDeclaredMethod("relay", String::class.java, StatusBarNotification::class.java,
            String::class.java, String::class.java, Pair::class.java, PanelConfig::class.java).apply { isAccessible = true }
        method.invoke(service, "App", sbn, "Title", null, "Summary" to "Private message", config)
        val sent = shadowOf(service.applicationContext as Application).broadcastIntents.last { it.action == RearActivity.ACTION_NOTIFICATION }
        assertEquals("", sent.getStringExtra(RearActivity.EXTRA_NOTIFICATION_MORE_TEXT))
    }
    @Test fun `removing a live notification deletes its tracker as well as its main picture`() {
        val service = relay()
        val notification = Notification.Builder(service, "audit").setContentTitle("Title").build()
        val sbn = StatusBarNotification("audit.app", "audit.app", 1, null, 1000, 0, 0, notification, android.os.Process.myUserHandle(), 0L)
        @Suppress("UNCHECKED_CAST")
        val live = NotificationRelay::class.java.getDeclaredField("liveKeys").apply { isAccessible = true }.get(service) as MutableSet<String>
        live.add(sbn.key)
        val main = picture(service, sbn.key).apply { writeText("picture") }
        val tracker = File(main.path.removeSuffix(".png") + "-t.png").apply { writeText("tracker") }
        service.onNotificationRemoved(sbn)
        assertFalse(main.exists()); assertFalse(tracker.exists())
    }

}
