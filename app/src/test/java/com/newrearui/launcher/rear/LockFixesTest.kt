package com.newrearui.launcher.rear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LockFixesTest {
    @Test fun `a stale cached NONE on a locked phone accepts a valid face or code proof`() {
        val lock = BackLock()
        lock.seen(true)
        val generation = lock.generation
        // requiresBackUnlock passes null (unknown) when a cached NONE meets isDeviceSecure.
        assertTrue(lock.locked(null, phoneLocked = true))
        // Face/code acceptance resolves the cached NONE through effectiveKind; it must accept.
        assertTrue(lock.accept(generation, BackLock.effectiveKind(BackLock.Kind.NONE, deviceSecure = null), phoneLocked = true))
        assertTrue(lock.unlockedHere)
        assertFalse(lock.locked(null, phoneLocked = true))
    }

    @Test fun `device security resolves a cached NONE consistently in locked and accept`() {
        val secure = BackLock()
        secure.seen(true)
        val secureGeneration = secure.generation
        assertTrue(secure.locked(BackLock.Kind.NONE, phoneLocked = true, deviceSecure = true))
        assertTrue(secure.locked(BackLock.Kind.NONE, phoneLocked = true, deviceSecure = null))
        assertFalse(secure.locked(BackLock.Kind.NONE, phoneLocked = true, deviceSecure = false))
        assertTrue(secure.accept(secureGeneration, BackLock.Kind.NONE, phoneLocked = true, deviceSecure = true))
        assertTrue(secure.unlockedHere)

        val insecure = BackLock()
        insecure.seen(true)
        val insecureGeneration = insecure.generation
        assertFalse(insecure.accept(insecureGeneration, BackLock.Kind.NONE, phoneLocked = true, deviceSecure = false))
        assertFalse(insecure.unlockedHere)
    }

    @Test fun `a stale NONE proof still cannot survive sleep or a new lock cycle`() {
        val lock = BackLock()
        lock.seen(true)
        val old = lock.generation
        lock.dark()
        assertFalse(lock.accept(old, BackLock.Kind.NONE, phoneLocked = true))
        assertFalse(lock.unlockedHere)
        val next = lock.generation
        lock.seen(false)
        assertFalse(lock.accept(next, BackLock.Kind.NONE, phoneLocked = true))
        assertFalse(lock.unlockedHere)
    }

    @Test fun `effective kind treats a cached NONE as unknown unless the device is known insecure`() {
        assertNull(BackLock.effectiveKind(BackLock.Kind.NONE, deviceSecure = true))
        assertNull(BackLock.effectiveKind(BackLock.Kind.NONE, deviceSecure = null))
        assertEquals(BackLock.Kind.NONE, BackLock.effectiveKind(BackLock.Kind.NONE, deviceSecure = false))
        assertEquals(BackLock.Kind.PIN, BackLock.effectiveKind(BackLock.Kind.PIN, deviceSecure = true))
        assertNull(BackLock.effectiveKind(null, deviceSecure = false))
    }

    @Test fun `the two-argument locked keeps NONE unlocked for callers without device security`() {
        val lock = BackLock()
        assertFalse(lock.locked(BackLock.Kind.NONE, phoneLocked = true))
        assertTrue(lock.locked(BackLock.Kind.PIN, phoneLocked = true))
    }
}
