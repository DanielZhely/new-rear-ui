package com.newrearui.launcher.service

import android.app.Application
import android.app.Notification
import android.service.notification.StatusBarNotification
import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.rear.RearActivity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationRelayTest {
    private fun relay() = Robolectric.buildService(NotificationRelay::class.java).create().get()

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
        method.invoke(service, "App", sbn, "Title", null, "Summary" to "Private message", config)
        val sent = shadowOf(service.applicationContext as Application)
            .broadcastIntents
            .last { it.action == RearActivity.ACTION_NOTIFICATION }
        assertEquals("", sent.getStringExtra(RearActivity.EXTRA_NOTIFICATION_MORE_TEXT))
    }
}
