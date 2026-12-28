package com.newrearui.launcher.rear

import android.graphics.Typeface
import com.newrearui.launcher.data.GlassElementKey
import com.newrearui.launcher.data.GlassElementOverride
import com.newrearui.launcher.data.GlassStyle
import com.newrearui.launcher.data.PanelTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShellNoticesTest {
    private val first = NoticeShade.Item("one", "app", "App", "First", "Message")
    private val second = first.copy(key = "two", title = "Second")

    @Test fun customLooksAreStableAcrossFramesAndUnconfiguredRowsUseTheBase() {
        val base = NoticeCard.Look(PanelTheme.GLASS, 1, 2, 3, style = GlassStyle.DEFAULT, bodyColor = 4)
        val style = GlassStyle.DEFAULT.copy(blur = 13f)
        val custom = GlassElementOverride(custom = true, style = style)
        val looks = ShellNotices.Looks(base, mapOf(
            GlassElementKey.NOTIF_2 to custom,
            GlassElementKey.NOTIF_BANNER to custom,
            GlassElementKey.NOTIF_CLEAR to GlassElementOverride(enabled = false),
        ))
        assertSame(looks.banner, looks.banner)
        assertSame(style, looks.banner.style)
        assertSame(looks.row(1), looks.row(1))
        assertSame(style, looks.row(1).style)
        assertSame(base, looks.row(0))
        assertSame(base, looks.row(4))
        assertSame(base, looks.row(40))
        assertFalse(looks.clear.glassEnabled)
        assertEquals(4, looks.clear.bodyColor)
    }

    /** Stop before creating a real SurfaceControl so the next update can be ordered precisely. */
    private fun shell(onBannerStart: () -> Unit): ShellNotices {
        val caller = Thread.currentThread()
        val shell = ShellNotices({
            if (Thread.currentThread() !== caller) {
                onBannerStart()
                throw InterruptedException()
            }
            1
        }, { RearGeometry.PRO17 }, {}, {})
        shell.face(PanelType.Face(Typeface.DEFAULT, false, false, 1f))
        return shell
    }

    @Test fun replacementArrivingWhileTheRendererStopsGetsItsOwnRenderer() {
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val restarted = CountDownLatch(1)
        val starts = AtomicInteger()
        val notices = shell {
            if (starts.incrementAndGet() == 1) {
                started.countDown()
                finish.await(5, TimeUnit.SECONDS)
            } else restarted.countDown()
        }
        try {
            notices.pop(first)
            assertTrue(started.await(3, TimeUnit.SECONDS))
            notices.pop(second)
            finish.countDown()
            assertTrue(restarted.await(3, TimeUnit.SECONDS))
            assertEquals(2, starts.get())
        } finally {
            finish.countDown()
            notices.closeNow("test")
        }
    }

    @Test fun frontRemovalCancelsTheBannerEvenWhenAnotherNotificationFromTheAppRemains() {
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val notices = shell {
            started.countDown()
            try {
                CountDownLatch(1).await(5, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                cancelled.countDown()
            }
        }
        try {
            notices.pop(first)
            assertTrue(started.await(3, TimeUnit.SECONDS))
            notices.items(ShellNotices.encode(listOf(second), emptyMap()))
            assertTrue(cancelled.await(3, TimeUnit.SECONDS))
        } finally {
            notices.closeNow("test")
        }
    }
}
