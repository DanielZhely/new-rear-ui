package com.newrearui.launcher.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Always-on after the lock: whether the back is lit again once the power button took it dark
 * with the front. Decided from what was on the back AT the lock.
 */
class LockRelightTest {

    @Test fun `the panel, awake, dark with the front - lit again into always-on`() {
        assertTrue(LockRelight.relight(wentDarkTogether = true, dozingAtLock = false, guestOnTopAtLock = false))
    }

    @Test fun `an already lit rear panel enters always-on when the front locks`() {
        assertTrue(
            LockRelight.relight(
                wentDarkTogether = false,
                dozingAtLock = false,
                guestOnTopAtLock = false,
                rearOnAtLock = true,
            ),
        )
    }

    @Test fun `a back that went dark on its own, earlier, stays dark`() {
        assertFalse(LockRelight.relight(wentDarkTogether = false, dozingAtLock = false, guestOnTopAtLock = false))
    }

    @Test fun `a guest on top at the lock is never shown at full brightness on a locked phone`() {
        assertFalse(LockRelight.relight(wentDarkTogether = true, dozingAtLock = false, guestOnTopAtLock = true))
    }

    @Test fun `a double-tap sleeping AOD relights when the front is locked`() {
        assertTrue(
            LockRelight.relight(
                wentDarkTogether = false,
                dozingAtLock = true,
                guestOnTopAtLock = false,
            ),
        )
    }

    @Test fun `a panel switched off for pocket mode stays asleep when the front locks`() {
        assertFalse(
            LockRelight.relight(
                wentDarkTogether = true,
                dozingAtLock = true,
                guestOnTopAtLock = false,
                pocketedAtLock = true,
            ),
        )
    }

    @Test fun `AOD deliberately slept after front unlock wakes again on the next front lock`() {
        assertTrue(
            LockRelight.relight(
                wentDarkTogether = false,
                dozingAtLock = true,
                guestOnTopAtLock = false,
                sleptAfterUnlock = true,
            ),
        )
    }

    @Test fun `unlock sleep does not reveal a guest app on the locked front screen`() {
        assertFalse(
            LockRelight.relight(
                wentDarkTogether = false,
                dozingAtLock = true,
                guestOnTopAtLock = true,
                sleptAfterUnlock = true,
            ),
        )
    }

    @Test fun `not knowing what was on the back is no relight`() {
        assertFalse(LockRelight.relight(wentDarkTogether = true, dozingAtLock = null, guestOnTopAtLock = false))
        assertFalse(LockRelight.relight(wentDarkTogether = true, dozingAtLock = false, guestOnTopAtLock = null))
    }

    @Test fun `Flex Mode (AON) always relights unless pocketed or guest app is on top`() {
        assertTrue(
            LockRelight.relight(
                wentDarkTogether = false,
                dozingAtLock = null,
                guestOnTopAtLock = false,
                flexMode = true,
            ),
        )
        assertTrue(
            LockRelight.relight(
                wentDarkTogether = false,
                dozingAtLock = false,
                guestOnTopAtLock = null,
                flexMode = true,
            ),
        )
        assertFalse(
            LockRelight.relight(
                wentDarkTogether = true,
                dozingAtLock = false,
                guestOnTopAtLock = true,
                flexMode = true,
            ),
        )
        assertFalse(
            LockRelight.relight(
                wentDarkTogether = true,
                dozingAtLock = true,
                guestOnTopAtLock = false,
                pocketedAtLock = true,
                flexMode = true,
            ),
        )
    }
}
