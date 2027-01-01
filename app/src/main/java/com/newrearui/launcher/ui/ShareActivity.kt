package com.newrearui.launcher.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import com.newrearui.launcher.data.ConfigStore
import com.newrearui.launcher.rear.RearActivity
import com.newrearui.launcher.rear.SharedPhotos
import com.newrearui.launcher.service.Graph

/**
 * "Share → Show on the back": a picture, or words, go to the back (SharedPhotos). What is seen
 * here is only their going (ShareFlyView): they are copied, the card flies, the back is lit and
 * told as the card turns over, and this is over.
 *
 * A picture's copy is made small enough to draw on the back and large enough to look into
 * (2400 pixels on its longer side): the back is 904 by 572, and the free look zooms in.
 */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        val fly = ShareFlyView(this)
        setContentView(fly)
        val uris: List<Uri> = when (intent?.action) {
            Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }.take(SharedPhotos.MAX)
        val words = if (uris.isEmpty()) intent?.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim().orEmpty().take(MAX_WORDS) else ""
        if (uris.isEmpty() && words.isEmpty()) { finish(); return }
        // Off the main thread: a large picture takes a moment to read. The streams' permission
        // lasts as long as this activity, so it is kept until they are read.
        val app = applicationContext
        val sharedFromPkg = if (words.isNotEmpty()) sharedFrom() else ""
        Thread {
            val tell = ArrayList<Intent>()
            var preview: Bitmap? = null
            var stamp = System.currentTimeMillis()
            if (words.isNotEmpty()) runCatching {
                val key = SharedPhotos.newKey(stamp)
                // THE APP THE WORDS CAME OUT OF heads their card, its icon and its name, as an
                // app heads its live card (the owner, 2026-11-19); none known, this app does.
                val from = sharedFromPkg
                val fromName = from.takeIf { it.isNotEmpty() }?.let { p ->
                    runCatching { app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(p, 0)).toString() }.getOrNull()
                } ?: runCatching { app.applicationInfo.loadLabel(app.packageManager).toString() }.getOrDefault("TergoUI")
                fromPkg = from
                fromLabel = fromName
                SharedPhotos.add(app, SharedPhotos.Photo(key, "", SharedPhotos.TEXT_COLOR, text = words, from = from, fromName = fromName))
                tell += Intent(RearActivity.ACTION_SNAP).setPackage(app.packageName)
                    .putExtra(RearActivity.EXTRA_NOTIFICATION_KEY, key)
                    .putExtra(RearActivity.EXTRA_NOTIFICATION_PKG, app.packageName)
                    .putExtra(RearActivity.EXTRA_NOTIFICATION_TEXT, words)
                    .putExtra(RearActivity.EXTRA_NOTIFICATION_APP, fromName)
                    .putExtra(RearActivity.EXTRA_SNAP_ICON_PKG, from)
                    .putExtra(RearActivity.EXTRA_SNAP_COLOR, SharedPhotos.TEXT_COLOR)
            }
            .onFailure { Log.w(TAG, "share text: ${it.message}") }
            // The last of several is the one on top, so they are read in their own order.
            for (uri in uris) runCatching { take(app, uri, stamp++) }.onFailure { Log.w(TAG, "share: ${it.message}") }.getOrNull()?.let { (told, bmp) ->
                tell += told
                preview?.takeIf { it !== bmp }?.recycle()
                preview = bmp
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    preview?.recycle()
                    if (tell.isNotEmpty()) {
                        pendingTell = tell
                        dispatchTellNow()
                    }
                    return@runOnUiThread
                }
                if (tell.isEmpty()) {
                    preview?.recycle()
                    Toast.makeText(this, "Couldn’t share that content", Toast.LENGTH_SHORT).show()
                    finish()
                    return@runOnUiThread
                }
                // SHARED ON THE BACK ITSELF (an app in App Portal; the owner, 2026-11-19): from the
                // back to the back there is no flight across — only the back's own arrival plays.
                val onBack = (display?.displayId ?: android.view.Display.DEFAULT_DISPLAY) != android.view.Display.DEFAULT_DISPLAY
                if (onBack) {
                    preview?.recycle()
                    for (i in tell) sendBroadcast(i.putExtra(RearActivity.EXTRA_SNAP_SHOW_NOW, true).putExtra(RearActivity.EXTRA_SNAP_SHARE_DIRECT, true))
                    finish(); overridePendingTransition(0, 0)
                    return@runOnUiThread
                }
                previewBitmap = preview
                activeFly = fly
                fly.picture = preview
                fly.words = words
                // At the size the back writes them: its slider's, kept by the panel's process (so read afresh).
                @Suppress("DEPRECATION")
                fly.wordsSize = runCatching { getSharedPreferences("rear_panel", MODE_MULTI_PROCESS).getFloat("snap_text_size", 0f) }.getOrDefault(0f)
                // A piece cut from the front screen (CropActivity) flies from where it stood.
                intent.getFloatArrayExtra(EXTRA_FROM)?.takeIf { it.size == 4 }?.let { fly.flyFrom = android.graphics.RectF(it[0], it[1], it[2], it[3]) }
                fly.fromName = fromLabel
                fly.fromIcon = runCatching { packageManager.getApplicationIcon(fromPkg.ifEmpty { packageName }) }.getOrNull()
                // As the card turns over: the back lit, unless it is in a pocket, and told to go to it.
                fly.onTurn = { dispatchTellNow() }
                pendingTell = tell
                fly.onDone = {
                    activeFly?.release()
                    previewBitmap?.takeIf { !it.isRecycled }?.recycle()
                    previewBitmap = null
                    finish(); overridePendingTransition(0, 0)
                }
                fly.play()
            }
        }.start()
    }

    override fun onDestroy() {
        dispatchTellNow()
        activeFly?.release()
        activeFly = null
        previewBitmap?.takeIf { !it.isRecycled }?.recycle()
        previewBitmap = null
        super.onDestroy()
    }

    private fun dispatchTellNow() {
        val list = pendingTell
        if (list.isEmpty() || !tellDispatched.compareAndSet(false, true)) return
        val app = applicationContext
        Thread {
            val bridge = runCatching { Graph.of(app).bridge }.getOrNull()
            val pocketed = bridge?.isPocketed() == true
            val wasDark = if (bridge != null && !pocketed) runCatching { bridge.wake("something shared") }.getOrDefault(false) else false
            for (i in list) app.sendBroadcast(i.putExtra(RearActivity.EXTRA_SNAP_SHOW_NOW, !pocketed).putExtra(RearActivity.EXTRA_SNAP_WAS_DARK, wasDark))
        }.start()
    }

    private val tellDispatched = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var pendingTell: List<Intent> = emptyList()

    private var previewBitmap: Bitmap? = null
    private var activeFly: ShareFlyView? = null
    @Volatile private var fromPkg = ""
    @Volatile private var fromLabel = ""

    /**
     * The app this was shared out of, by who started this — the share sheet starts its choice as
     * the app that opened it. Empty when that is not an app of the user's: the system, this app
     * itself, or one with nothing to open.
     */
    private fun sharedFrom(): String {
        val who = referrer?.takeIf { it.scheme == "android-app" }?.host.orEmpty()
        if (who.isEmpty() || who == "android" || who == packageName) return ""
        if (who.contains("systemui") || who.contains("intentresolver") || who.contains("chooser")) return ""
        if (packageManager.getLaunchIntentForPackage(who) == null) return ""
        return who
    }

    /** [uri]'s picture copied and listed: what the back is to be told, and the picture for the card that flies. */
    private fun take(app: Context, uri: Uri, stamp: Long): Pair<Intent, Bitmap>? {
        val loaded = SharedImageImport.read(app, uri, stamp) ?: return null
        val photo = loaded.photo
        return Intent(RearActivity.ACTION_SNAP).setPackage(app.packageName)
            .putExtra(RearActivity.EXTRA_NOTIFICATION_KEY, photo.key)
            .putExtra(RearActivity.EXTRA_NOTIFICATION_PKG, app.packageName)
            .putExtra(RearActivity.EXTRA_SNAP_PHOTO, photo.path)
            .putExtra(RearActivity.EXTRA_SNAP_COLOR, photo.color) to loaded.bitmap
    }

    companion object {
        /** Where on the screen the picture stood, for one cut from it: left, top, right, bottom, in parts of the screen. */
        const val EXTRA_FROM = "com.newrearui.launcher.share_from"
        private const val TAG = "NewRearUiShare"
        /** As many of the shared words as are kept: more than the back can show at once. */
        private const val MAX_WORDS = 600
    }
}
