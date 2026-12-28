package com.newrearui.launcher.rear

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Choreographer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Drive the shell's camera layers from vsync, without blocking on input or window-manager queries. */
internal object CameraFrameClock {
    private val handler by lazy {
        val thread = HandlerThread("rear-camera-frames", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        Handler(thread.looper)
    }

    fun animate(frame: (timeMs: Long, vsyncId: Long) -> Boolean) {
        val finished = CountDownLatch(1)
        val lock = Any()
        var closed = false
        var failure: Throwable? = null
        check(handler.post {
            runCatching {
                val choreographer = Choreographer.getInstance()
                choreographer.postVsyncCallback(object : Choreographer.VsyncCallback {
                    override fun onVsync(data: Choreographer.FrameData) {
                        synchronized(lock) {
                            if (closed) return
                            try {
                                val time = TimeUnit.NANOSECONDS.toMillis(data.frameTimeNanos)
                                if (frame(time, data.preferredFrameTimeline.vsyncId)) {
                                    choreographer.postVsyncCallback(this)
                                } else finished.countDown()
                            } catch (error: Throwable) {
                                failure = error
                                finished.countDown()
                            }
                        }
                    }
                })
            }.onFailure {
                failure = it
                finished.countDown()
            }
        })
        try {
            finished.await(13, TimeUnit.SECONDS)
        } finally {
            // Take ownership back before the caller removes its layers.
            synchronized(lock) { closed = true }
        }
        failure?.let { throw it }
    }
}
