package com.newrearui.launcher.ui.video

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CancellationException

class ExportGuardTest {
    @Test fun `cancellation is observed after work has already started`() {
        var cancelled = false
        val guard = ExportGuard({ cancelled })
        guard.check()
        cancelled = true
        assertThrows(CancellationException::class.java) { guard.check() }
    }
    @Test fun `a stalled codec cannot wait forever`() {
        var now = 100L
        val guard = ExportGuard({ false }, nowMs = { now })
        now += 10_000L
        assertThrows(IOException::class.java) { guard.check() }
    }
    @Test fun `a long export remains allowed while it keeps making progress`() {
        var now = 0L
        val guard = ExportGuard({ false }, nowMs = { now })
        repeat(20) { now += 9_000L; guard.check(); guard.progress() }
    }
    @Test fun `oversized frame stretches are rejected before allocation and budgets reset per stretch`() {
        val guard = ExportGuard({ false }, maxBufferedBytes = 10)
        guard.reserve(6)
        assertThrows(IOException::class.java) { guard.reserve(5) }
        guard.beginStretch()
        guard.reserve(10)
    }
}
