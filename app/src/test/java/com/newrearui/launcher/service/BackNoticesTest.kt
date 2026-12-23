package com.newrearui.launcher.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BackNoticesTest {
    @Test fun `loading a notification icon does not recycle the package managers shared bitmap`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val bitmap = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xFF00FF00.toInt())
        val pkg = "audit.bitmap.owner"
        shadowOf(context.packageManager).setApplicationIcon(pkg, BitmapDrawable(context.resources, bitmap))
        @Suppress("UNCHECKED_CAST")
        val icons = BackNotices::class.java.getDeclaredField("icons").apply { isAccessible = true }.get(BackNotices) as MutableMap<String, ByteArray>
        icons.remove(pkg)
        try {
            val load = BackNotices::class.java.getDeclaredMethod("loadIcon", Context::class.java, String::class.java).apply { isAccessible = true }
            load.invoke(BackNotices, context, pkg)
            assertTrue("icon must have been encoded", icons[pkg]?.isNotEmpty() == true)
            assertFalse("borrowed package-manager bitmap was recycled", bitmap.isRecycled)
            assertEquals(0xFF00FF00.toInt(), bitmap.getPixel(0, 0))
        } finally { icons.remove(pkg); if (!bitmap.isRecycled) bitmap.recycle() }
    }
}
