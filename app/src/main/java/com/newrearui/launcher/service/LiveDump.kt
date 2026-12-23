package com.newrearui.launcher.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import com.newrearui.launcher.BuildConfig
import java.io.File

/**
 * DEBUG BUILDS ONLY: everything a ride app's notification carries, written out to be read —
 * its extras by name and kind, every picture in them, and its own layouts drawn as the system
 * would draw them. For designing those apps' cards from what they really send, not from a guess.
 * Under the app's external files, in live-dump/, a folder a post.
 */
object LiveDump {
    private val APPS = setOf(
        "ee.mtakso.client", "com.ubercab", "com.bolt.deliveryclient", "com.ubercab.eats",
        "com.google.android.apps.maps", "com.autonavi.minimap", "com.waze",
        // Calls and alarms, for their cards' own controls: the dialer, the clock, and apps that ring.
        "com.android.contacts", "com.android.incallui", "com.android.server.telecom", "com.android.deskclock",
        "com.whatsapp", "org.telegram.messenger", "org.thoughtcrime.securesms",
    )
    private var count = 0

    fun dump(context: Context, sbn: StatusBarNotification) {
        if (!BuildConfig.DEBUG || sbn.packageName !in APPS) return
        runCatching {
            val n = sbn.notification
            val stamp = java.text.SimpleDateFormat("HHmmss-SSS", java.util.Locale.US).format(java.util.Date())
            val dir = File(context.getExternalFilesDir(null), "live-dump/$stamp-${sbn.packageName}-${sbn.id}-${count++}")
            dir.mkdirs()
            val out = StringBuilder()
            out.appendLine("key=${sbn.key} ongoing=${sbn.isOngoing} clearable=${sbn.isClearable}")
            out.appendLine("flags=0x${Integer.toHexString(n.flags)} category=${n.category} channel=${n.channelId} color=0x${Integer.toHexString(n.color)}")
            out.appendLine("when=${n.`when`} group=${n.group} tickerText=${n.tickerText}")
            out.appendLine("contentView=${n.contentView?.layoutId} big=${n.bigContentView?.layoutId} headsUp=${n.headsUpContentView?.layoutId}")
            out.appendLine("actions=${n.actions?.joinToString { it.title.toString() }}")
            n.actions?.forEachIndexed { i, a ->
                out.appendLine("action[$i] title=${a.title} semantic=${a.semanticAction} remoteInputs=${a.remoteInputs?.size ?: 0} activity=${a.actionIntent?.isActivity} auth=${a.isAuthenticationRequired}")
            }
            out.appendLine("fullScreenIntent=${n.fullScreenIntent != null} contentIntent=${n.contentIntent != null}")
            var pics = 0
            fun save(name: String, bmp: Bitmap) {
                File(dir, "${pics++}-${name.replace(Regex("[^A-Za-z0-9._-]"), "_")}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            fun icon(name: String, icon: Icon?) {
                val d = runCatching { icon?.loadDrawable(context) }.getOrNull() ?: return
                val w = d.intrinsicWidth.takeIf { it > 0 } ?: 256
                val h = d.intrinsicHeight.takeIf { it > 0 } ?: 256
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                d.setBounds(0, 0, w, h); d.draw(Canvas(bmp))
                save("$name-${w}x$h", bmp)
            }
            fun walk(prefix: String, value: Any?, depth: Int) {
                when (value) {
                    is Bundle -> {
                        out.appendLine("$prefix = Bundle {")
                        @Suppress("DEPRECATION")
                        for (k in value.keySet().sorted()) walk("$prefix.$k", runCatching { value.get(k) }.getOrNull(), depth + 1)
                        out.appendLine("}")
                    }
                    is Icon -> { out.appendLine("$prefix = Icon $value"); icon(prefix, value) }
                    is Bitmap -> { out.appendLine("$prefix = Bitmap ${value.width}x${value.height}"); save("$prefix-${value.width}x${value.height}", value) }
                    is Array<*> -> { out.appendLine("$prefix = Array[${value.size}]"); if (depth < 6) value.forEachIndexed { i, v -> walk("$prefix[$i]", v, depth + 1) } }
                    is List<*> -> { out.appendLine("$prefix = List[${value.size}]"); if (depth < 6) value.forEachIndexed { i, v -> walk("$prefix[$i]", v, depth + 1) } }
                    is IntArray -> out.appendLine("$prefix = IntArray ${value.joinToString()}")
                    is LongArray -> out.appendLine("$prefix = LongArray ${value.joinToString()}")
                    is android.text.Spanned -> {
                        // How the words are marked up: an app that sets the street in bold has split its own sentence for us.
                        out.appendLine("$prefix = Spanned ($value)")
                        for (span in value.getSpans(0, value.length, Any::class.java)) {
                            val from = value.getSpanStart(span); val to = value.getSpanEnd(span)
                            val more = (span as? android.text.style.StyleSpan)?.let { " style=${it.style}" }.orEmpty()
                            out.appendLine("$prefix   span ${span.javaClass.simpleName}$more [$from,$to) \"${value.subSequence(from, to)}\"")
                        }
                    }
                    null -> out.appendLine("$prefix = null")
                    else -> out.appendLine("$prefix = ${value.javaClass.simpleName} (${value})")
                }
            }
            walk("extras", n.extras, 0)
            icon("smallIcon", n.smallIcon)
            icon("largeIcon", n.getLargeIcon())
            fun layout(name: String, views: RemoteViews?) {
                views ?: return
                runCatching {
                    val host = FrameLayout(context)
                    val v = views.apply(context, host)
                    val w = 1080
                    v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    val h = v.measuredHeight.coerceIn(1, 3000)
                    v.layout(0, 0, w, h)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    v.draw(Canvas(bmp))
                    save("layout-$name-${w}x$h", bmp)
                    // And what it is made of: every text and its place.
                    fun tree(view: View, indent: String) {
                        val id = runCatching { view.resources.getResourceEntryName(view.id) }.getOrDefault("-")
                        val text = (view as? android.widget.TextView)?.text?.toString()?.let { " text=\"$it\"" }.orEmpty()
                        val bar = (view as? android.widget.ProgressBar)?.let { " progress=${it.progress}/${it.max}" }.orEmpty()
                        out.appendLine("$indent${view.javaClass.simpleName} id=$id ${view.left},${view.top} ${view.width}x${view.height} vis=${view.visibility}$text$bar")
                        (view as? android.view.ViewGroup)?.let { g -> for (i in 0 until g.childCount) tree(g.getChildAt(i), "$indent  ") }
                    }
                    out.appendLine("--- layout $name ---")
                    tree(v, "")
                }.onFailure { out.appendLine("layout $name failed: $it") }
            }
            layout("content", n.contentView)
            layout("big", n.bigContentView)
            layout("headsUp", n.headsUpContentView)
            File(dir, "notification.txt").writeText(out.toString())
        }.onFailure { android.util.Log.w("LiveDump", "dump failed: $it") }
    }
}
