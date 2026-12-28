package com.newrearui.launcher.service

import android.app.Notification
import android.graphics.drawable.Icon
import android.media.session.MediaSession
import android.service.notification.StatusBarNotification

/** Main-process, main-thread bridge for players that publish art only in MediaStyle. */
internal object MediaNoticeArt {
    class Entry(val token: MediaSession.Token, val pkg: String, val title: String, val icon: Icon, val revision: Long)
    private val entries = linkedMapOf<String, Entry>()
    private var revision = 0L
    var changed: (() -> Unit)? = null

    fun find(token: MediaSession.Token, pkg: String, title: String): Entry? =
        entries.values.lastOrNull {
            it.token == token && it.pkg == pkg && it.title.equals(title.trim(), ignoreCase = true)
        }

    fun clear() {
        if (entries.isEmpty()) return
        entries.clear()
        changed?.invoke()
    }

    fun remove(key: String) {
        if (entries.remove(key) != null) changed?.invoke()
    }

    fun post(sbn: StatusBarNotification) {
        val n = sbn.notification
        val entry = runCatching {
            val token = n.extras.getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token::class.java)
                ?: return@runCatching null
            val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
                ?.takeIf { it.isNotEmpty() } ?: return@runCatching null
            val icon = n.getLargeIcon() ?: return@runCatching null
            // Never open a URI supplied by another application's notification.
            if (icon.type != Icon.TYPE_BITMAP && icon.type != Icon.TYPE_ADAPTIVE_BITMAP) return@runCatching null
            Entry(token, sbn.packageName, title, icon, ++revision)
        }.getOrNull() ?: return remove(sbn.key)
        entries.remove(sbn.key)
        entries[sbn.key] = entry
        if (entries.size > 6) entries.remove(entries.keys.first())
        changed?.invoke()
    }
}
