package dev.kb896.aiusage.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import dev.kb896.aiusage.data.ConfigStore
import dev.kb896.aiusage.rear.RearActivity
import dev.kb896.aiusage.rear.SharedPhotos
import dev.kb896.aiusage.service.Graph

/**
 * "Share → Show on the back": a picture, or words, go to the back (SharedPhotos). What is seen
 * here is only their going (ShareFlyView): they are copied, the card flies, the back is lit and
 * told as the card turns over, and this is over.
 *
 * A picture's copy is made small enough to draw on the back and large enough to look into
 * ([MAX_SIDE] on its longer side): the back is 904 by 572, and the free look zooms in.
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
        Thread {
            val tell = ArrayList<Intent>()
            var preview: Bitmap? = null
            var stamp = System.currentTimeMillis()
            if (words.isNotEmpty()) {
                val key = "${SharedPhotos.KEY}$stamp"
                // THE APP THE WORDS CAME OUT OF heads their card, its icon and its name, as an
                // app heads its live card (the owner, 2026-11-19); none known, this app does.
                val from = sharedFrom()
                val fromName = from.takeIf { it.isNotEmpty() }?.let { p ->
                    runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(p, 0)).toString() }.getOrNull()
                } ?: runCatching { applicationInfo.loadLabel(packageManager).toString() }.getOrDefault("New Rear UI")
                fromPkg = from
                fromLabel = fromName
                SharedPhotos.add(this, SharedPhotos.Photo(key, "", SharedPhotos.TEXT_COLOR, text = words, from = from, fromName = fromName))
                tell += Intent(RearActivity.ACTION_LIVE).setPackage(packageName)
                    .putExtra(RearActivity.EXTRA_NOTIFICATION_KEY, key)
                    .putExtra(RearActivity.EXTRA_NOTIFICATION_PKG, packageName)
                    .putExtra(RearActivity.EXTRA_NOTIFICATION_TEXT, words)
                    .putExtra(RearActivity.EXTRA_LIVE_PINNED, true)
                    .putExtra(RearActivity.EXTRA_NOTIFICATION_APP, fromName)
                    .putExtra(RearActivity.EXTRA_LIVE_ICON_PKG, from)
                    .putExtra(RearActivity.EXTRA_LIVE_COLOR, SharedPhotos.TEXT_COLOR)
            }
            // The last of several is the one on top, so they are read in their own order.
            for (uri in uris) runCatching { take(uri, stamp++) }.onFailure { Log.w(TAG, "share: ${it.message}") }.getOrNull()?.let { (told, bmp) ->
                tell += told
                preview = bmp
            }
            runOnUiThread {
                if (tell.isEmpty()) {
                    Toast.makeText(this, "Couldn’t read that picture", Toast.LENGTH_SHORT).show()
                    finish()
                    return@runOnUiThread
                }
                // SHARED ON THE BACK ITSELF (an app in App Portal; the owner, 2026-11-19): from the
                // back to the back there is no flight across — only the back's own arrival plays.
                val onBack = (display?.displayId ?: android.view.Display.DEFAULT_DISPLAY) != android.view.Display.DEFAULT_DISPLAY
                if (onBack) {
                    for (i in tell) sendBroadcast(i.putExtra(RearActivity.EXTRA_LIVE_SHOW_NOW, true).putExtra(RearActivity.EXTRA_LIVE_SHARE_DIRECT, true))
                    finish(); overridePendingTransition(0, 0)
                    return@runOnUiThread
                }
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
                fly.onTurn = {
                    Thread {
                        val bridge = runCatching { Graph.of(this).bridge }.getOrNull()
                        val pocketed = bridge?.isPocketed() == true
                        val wasDark = if (bridge != null && !pocketed) runCatching { bridge.wake("something shared") }.getOrDefault(false) else false
                        for (i in tell) sendBroadcast(i.putExtra(RearActivity.EXTRA_LIVE_SHOW_NOW, !pocketed).putExtra(RearActivity.EXTRA_LIVE_WAS_DARK, wasDark))
                    }.start()
                }
                fly.onDone = { finish(); overridePendingTransition(0, 0) }
                fly.play()
            }
        }.start()
    }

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
    private fun take(uri: Uri, stamp: Long): Pair<Intent, Bitmap>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        var bmp = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        // As the camera held it: the file's own word for which way is up.
        val turn = runCatching {
            contentResolver.openInputStream(uri)?.use { android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1) }
        }.getOrNull() ?: 1
        val degrees = when (turn) { 3 -> 180f; 6 -> 90f; 8 -> 270f; else -> 0f }
        val longest = maxOf(bmp.width, bmp.height)
        if (degrees != 0f || longest > MAX_SIDE) {
            val m = android.graphics.Matrix()
            if (longest > MAX_SIDE) m.postScale(MAX_SIDE.toFloat() / longest, MAX_SIDE.toFloat() / longest)
            if (degrees != 0f) m.postRotate(degrees)
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        }
        val (key, file) = SharedPhotos.slot(this, stamp)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        // The card's ground is the picture's own colour, taken from it small.
        val tiny = Bitmap.createScaledBitmap(bmp, 8, 8, true)
        var r = 0; var g = 0; var b = 0
        for (y in 0 until 8) for (x in 0 until 8) { val c = tiny.getPixel(x, y); r += c shr 16 and 0xFF; g += c shr 8 and 0xFF; b += c and 0xFF }
        val color = (0xFF shl 24) or (r / 64 shl 16) or (g / 64 shl 8) or (b / 64)
        SharedPhotos.add(this, SharedPhotos.Photo(key, file.path, color))
        return Intent(RearActivity.ACTION_LIVE).setPackage(packageName)
            .putExtra(RearActivity.EXTRA_NOTIFICATION_KEY, key)
            .putExtra(RearActivity.EXTRA_NOTIFICATION_PKG, packageName)
            .putExtra(RearActivity.EXTRA_LIVE_PHOTO, file.path)
            .putExtra(RearActivity.EXTRA_LIVE_COLOR, color) to bmp
    }

    companion object {
        /** Where on the screen the picture stood, for one cut from it: left, top, right, bottom, in parts of the screen. */
        const val EXTRA_FROM = "dev.kb896.aiusage.share_from"
        private const val TAG = "AiUsageShare"
        private const val MAX_SIDE = 2400
        /** As many of the shared words as are kept: more than the back can show at once. */
        private const val MAX_WORDS = 600
    }
}
