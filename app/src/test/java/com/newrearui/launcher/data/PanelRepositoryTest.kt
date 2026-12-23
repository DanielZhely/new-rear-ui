package com.newrearui.launcher.data

import org.junit.Assert.*
import org.junit.Test

class PanelRepositoryTest {
    @Test fun `cached state retains its timestamp without reconnecting old accounts`() {
        val repository = PanelRepository()
        repository.restore(PanelState(42L))
        assertEquals(42L, repository.state.value.fetchedAt)
    }

    @Test fun `local refresh publishes state and notifies the service`() {
        val repository = PanelRepository()
        var completed = false
        repository.onFetchCompleted = { completed = true }
        repository.refresh()
        assertTrue(completed)
        assertTrue(repository.state.value.fetchedAt > 0L)
    }
}
