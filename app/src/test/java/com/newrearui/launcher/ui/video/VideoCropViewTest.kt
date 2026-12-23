package com.newrearui.launcher.ui.video

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.view.TextureView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource
import org.robolectric.Shadows.shadowOf
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class VideoCropViewTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val uri = Uri.parse("content://video.audit/source")
    private var view: VideoCropView? = null
    private var surface: SurfaceTexture? = null
    private var created: MediaPlayer? = null
    @Before fun setup() {
        ShadowMediaPlayer.resetStaticState()
        ShadowMediaPlayer.setCreateListener { player, _ -> created = player }
    }
    @After fun close() { view?.release(); created?.release(); surface?.release(); ShadowMediaPlayer.resetStaticState() }
    private fun open(): VideoCropView {
        val v = VideoCropView(context).also { view = it }
        v.setVideo(uri, 0f, 0f, 1f)
        val texture = (0 until v.childCount).map { v.getChildAt(it) }.filterIsInstance<TextureView>().single()
        val st = SurfaceTexture(0).also { surface = it }
        texture.surfaceTextureListener!!.onSurfaceTextureAvailable(st, 100, 100)
        return v
    }
    @Test fun `a player allocated before a data source failure is released`() {
        ShadowMediaPlayer.addException(DataSource.toDataSource(context, uri), IOException("source disappeared"))
        open()
        assertNotNull(created)
        assertEquals(ShadowMediaPlayer.State.END, shadowOf(created!!).state)
    }
    @Test fun `the full length preview loops after natural completion`() {
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(context, uri), ShadowMediaPlayer.MediaInfo(1000, 0))
        val v = open()
        v.loopRange(250L, 1000L)
        val player = created!!
        val shadow = shadowOf(player)
        shadow.invokePreparedListener()
        assertTrue(player.isPlaying)
        shadow.invokeCompletionListener()
        assertTrue("the preview stopped at the end of the source", player.isPlaying)
        assertEquals(250, shadow.pendingSeek)
    }
}
