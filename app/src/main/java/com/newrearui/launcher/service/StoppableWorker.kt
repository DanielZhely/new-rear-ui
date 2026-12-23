package com.newrearui.launcher.service

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/** Owns a service's queued work and safely ignores callbacks delivered after shutdown. */
internal class StoppableWorker(
    private val executor: ExecutorService = Executors.newSingleThreadExecutor(),
) : AutoCloseable {
    private val stopped = AtomicBoolean(false)
    fun execute(work: () -> Unit) {
        if (stopped.get()) return
        try {
            executor.execute { if (!stopped.get()) work() }
        } catch (e: RejectedExecutionException) {
            if (!stopped.get()) throw e
        }
    }
    override fun close() {
        if (stopped.compareAndSet(false, true)) executor.shutdownNow()
    }
}
