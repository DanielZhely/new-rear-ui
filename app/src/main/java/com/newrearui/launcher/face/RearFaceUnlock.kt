package com.newrearui.launcher.face

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.os.IBinder
import android.view.Display
import com.newrearui.launcher.IRearFaceCheck
import com.newrearui.launcher.Panel

/** Lives with the visible rear activity. No camera access from the shell or a background service. */
internal class RearFaceUnlock(private val activity: Activity, private val awake: () -> Boolean) {
    private var active: IRearFaceCheck? = null
    private var scan: FaceScan? = null
    private val death = IBinder.DeathRecipient {
        activity.mainExecutor.execute { if (active?.asBinder()?.isBinderAlive == false) cancel() }
    }

    private fun allowed(): Boolean {
        val display = activity.display
        return awake() && !activity.isFinishing && !activity.isDestroyed &&
            display?.displayId == Panel.DISPLAY_ID && display.state == Display.STATE_ON &&
            activity.getSystemService(KeyguardManager::class.java).isDeviceLocked
    }

    fun receive(intent: Intent) {
        val token = intent.extras?.getBinder("check") ?: return
        if (!intent.getBooleanExtra("start", false)) {
            if (active?.asBinder() == token) cancel()
            return
        }
        cancel()
        val check = IRearFaceCheck.Stub.asInterface(token)
        if (!allowed() || !FaceStore(activity).enrolled()) {
            runCatching { check.report(IRearFaceCheck.STOPPED) }
            return
        }
        active = check
        if (runCatching { token.linkToDeath(death, 0) }.isFailure) {
            cancel()
            return
        }
        fun report(code: Int) {
            if (active === check) runCatching { check.report(code) }.onFailure { cancel() }
        }
        val camera = FaceScan(activity, preview = null, onHint = { hint ->
            report(when (hint) {
                FaceHint.OPEN -> IRearFaceCheck.OPEN_EYES
                FaceHint.CLOSER -> IRearFaceCheck.CLOSER
                FaceHint.CENTER -> IRearFaceCheck.CENTER
                FaceHint.ALONE -> IRearFaceCheck.ALONE
                FaceHint.STILL -> IRearFaceCheck.STILL
                FaceHint.LIGHT -> IRearFaceCheck.LIGHT
                else -> IRearFaceCheck.LOOK
            })
        }, onResult = { result ->
            if (active === check) {
                report(when {
                    !allowed() -> IRearFaceCheck.STOPPED
                    result is FaceScan.Result.Matched -> IRearFaceCheck.MATCHED
                    result is FaceScan.Result.Failure && result.reason == FaceHint.MISMATCH -> IRearFaceCheck.FAILED
                    result is FaceScan.Result.Failure && result.reason == FaceHint.TIMEOUT -> IRearFaceCheck.STOPPED
                    else -> IRearFaceCheck.UNAVAILABLE
                })
                release()
            }
        })
        scan = camera
        report(IRearFaceCheck.LOOK)
        if (active === check) camera.start()
    }

    private fun release() {
        runCatching { active?.asBinder()?.unlinkToDeath(death, 0) }
        active = null
        scan?.stop()
        scan = null
    }

    fun cancel() {
        val check = active ?: return
        release()
        runCatching { check.report(IRearFaceCheck.STOPPED) }
    }
}
