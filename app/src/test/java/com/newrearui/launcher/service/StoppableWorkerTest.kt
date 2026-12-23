package com.newrearui.launcher.service

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class StoppableWorkerTest {
    @Test fun `shutdown interrupts active work drops queued callbacks and rejects no late callers`() {
        val worker = StoppableWorker()
        val entered = CountDownLatch(1)
        val ended = CountDownLatch(1)
        val called = AtomicInteger()
        worker.execute {
            entered.countDown()
            try { CountDownLatch(1).await() } catch (_: InterruptedException) { ended.countDown() }
        }
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            worker.execute { called.incrementAndGet() }
            worker.close()
            worker.execute { called.incrementAndGet() }
            assertTrue(ended.await(2, TimeUnit.SECONDS))
            assertEquals(0, called.get())
        } finally {
            worker.close()
        }
    }
}
