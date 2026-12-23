package com.newrearui.launcher.ui.video

import java.io.IOException
import java.util.concurrent.CancellationException

/** Bounds work even while a codec is stalled or a keyframe stretch is unexpectedly long. */
internal class ExportGuard(
    private val cancelled: () -> Boolean,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val timeoutMs: Long = 10_000L,
    private val maxBufferedBytes: Long = (Runtime.getRuntime().maxMemory() / 4L).coerceIn(4L * 1024 * 1024, 64L * 1024 * 1024),
) {
    private var lastProgress = nowMs()
    private var buffered = 0L
    fun check() {
        if (cancelled() || Thread.currentThread().isInterrupted) throw CancellationException("Video export cancelled")
        if (nowMs() - lastProgress >= timeoutMs) throw IOException("Video codec stopped making progress")
    }
    fun progress() { lastProgress = nowMs() }
    fun beginStretch() { buffered = 0L; progress() }
    fun reserve(bytes: Int) {
        check()
        if (bytes <= 0 || bytes.toLong() > maxBufferedBytes - buffered) throw IOException("Reverse video stretch exceeds memory budget")
        buffered += bytes.toLong()
    }
}
