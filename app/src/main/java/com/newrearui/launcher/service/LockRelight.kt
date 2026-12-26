package com.newrearui.launcher.service

/**
 * Whether locking the front lights the back again, into the panel's always-on.
 *
 * HyperOS sleeps both displays on the power button, so with always-on switched on the back is
 * woken a moment after the lock and the panel, woken with always-on on, dims into it. That
 * relight asked only whether the back went dark WITH the front — and so it also lit whatever
 * else was on the back at the lock:
 *
 *  - a GUEST app on top (App Portal), shown at full brightness on a locked phone, in a hand or
 *    a pocket, where the panel's always-on would have been a dimmed page under a slider;
 *  - a panel switched off specifically by pocket mode.
 *
 * Both are read AT the lock, not when the relight is due: by then the sleep itself may have
 * changed them (the panel answers its display going dark). With AOD enabled, even a rear panel
 * deliberately asleep is brought back after the front locks, unless pocket mode or a guest app
 * explicitly owns the display. Not knowing whether the panel was dozing is still no relight.
 */
object LockRelight {
    fun relight(
        wentDarkTogether: Boolean,
        dozingAtLock: Boolean?,
        guestOnTopAtLock: Boolean?,
        sleptAfterUnlock: Boolean = false,
        rearOnAtLock: Boolean = false,
        pocketedAtLock: Boolean = false,
        flexMode: Boolean = false,
    ): Boolean {
        if (pocketedAtLock) return false
        if (flexMode) return guestOnTopAtLock != true
        return guestOnTopAtLock == false &&
            dozingAtLock != null &&
            (sleptAfterUnlock || dozingAtLock || wentDarkTogether || rearOnAtLock)
    }
}
