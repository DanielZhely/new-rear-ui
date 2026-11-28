package dev.kb896.aiusage.service

import android.content.Context
import dev.kb896.aiusage.BuildConfig

/** Update delivery is left to the distributor of each fork. */
object UpdateCheck {
    data class Release(val tag: String, val notes: String)

    fun version(context: Context): String = BuildConfig.VERSION_NAME

    suspend fun maybe(context: Context): Boolean = false

    fun available(context: Context): Release? = null

    fun fetch(): Release? = null

    /** "v0.7.4" against "0.7.3" or "0.7.4-dev": numerically, by the base version. */
    fun newer(remoteTag: String, local: String): Boolean {
        fun parts(v: String) = v.removePrefix("v").substringBefore("-").split(".").map { it.toIntOrNull() ?: 0 }
        val r = parts(remoteTag)
        val l = parts(local)
        for (i in 0 until maxOf(r.size, l.size)) {
            val a = r.getOrElse(i) { 0 }
            val b = l.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    /** The release notes as plain text: the markdown that reads badly in a notification stripped. */
    fun plain(notes: String): String = notes
        .replace(Regex("\\*\\*(.+?)\\*\\*"), "$1")
        .replace(Regex("`([^`]*)`"), "$1")
        .replace(Regex("^#+[ \\t]*", RegexOption.MULTILINE), "")
        .replace(Regex("^[ \\t]*[-*]{1}[ \\t]+", RegexOption.MULTILINE), "• ")
        .replace(Regex("\\[([^\\]]+)\\]\\([^)]*\\)"), "$1")
        .trim()
}
