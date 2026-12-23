package com.newrearui.launcher.rear

import androidx.test.core.app.ApplicationProvider
import com.newrearui.launcher.data.PanelConfig
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NoticePrivacyTest {
    @Test fun `changing privacy masks notifications that were already stored`() {
        val view = RearDialView(ApplicationProvider.getApplicationContext())
        val cls = RearDialView::class.java.declaredClasses.first { it.simpleName == "Notice" }
        val ctor = cls.getDeclaredConstructor(*Array(7) { String::class.java }).apply { isAccessible = true }
        val notice = ctor.newInstance("App", "audit.private", "Title", "Private body", "Summary", "Private summary", "key")
        val shown = RearDialView::class.java.getDeclaredMethod("shown", cls).apply { isAccessible = true }
        val text = cls.getDeclaredMethod("getText").apply { isAccessible = true }
        val moreText = cls.getDeclaredMethod("getMoreText").apply { isAccessible = true }
        view.config = PanelConfig.DEFAULT.copy(showNotificationText = true)
        assertEquals("Private body", text.invoke(shown.invoke(view, notice)))
        for (config in listOf(view.config.copy(showNotificationText = false), view.config.copy(privateNotificationPackages = setOf("audit.private")))) {
            view.config = config
            val masked = shown.invoke(view, notice)
            assertEquals("", text.invoke(masked)); assertEquals("", moreText.invoke(masked))
        }
    }
    @Test fun `the shell shade applies updated privacy to its existing rows`() {
        val shell = ShellNotices({ 1 }, { RearGeometry.PRO17 }, {}, {})
        val item = NoticeShade.Item("key", "audit.private", "App", "Title", "Private body")
        val shown = ShellNotices::class.java.getDeclaredMethod("shown", NoticeShade.Item::class.java).apply { isAccessible = true }
        val visible = PanelConfig.DEFAULT.copy(showNotificationText = true)
        shell.privacy(visible)
        assertEquals("Private body", (shown.invoke(shell, item) as NoticeShade.Item).text)
        shell.privacy(visible.copy(privateNotificationPackages = setOf("audit.private")))
        assertEquals("", (shown.invoke(shell, item) as NoticeShade.Item).text)
        shell.privacy(visible)
        assertEquals("Private body", (shown.invoke(shell, item) as NoticeShade.Item).text)
    }

}
