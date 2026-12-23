package com.newrearui.launcher.service

import android.content.Context
import com.newrearui.launcher.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.TimeUnit

/** Checks the public GitHub releases for this repository; installation stays user-controlled. */
object UpdateCheck {
    data class Release(val tag: String, val name: String, val notes: String, val url: String)

    data class State(
        val checking: Boolean = false,
        val checked: Boolean = false,
        val release: Release? = null,
        val error: String? = null,
    )

    private const val REPOSITORY = "DanielZhely/new-rear-ui"
    private const val RELEASES_URL = "https://api.github.com/repos/$REPOSITORY/releases/latest"
    private const val PREFS = "release_updates"
    private const val CHECKED_AT = "checked_at"
    private const val RELEASE_TAG = "release_tag"
    private const val RELEASE_NAME = "release_name"
    private const val RELEASE_NOTES = "release_notes"
    private const val RELEASE_URL = "release_url"
    private const val CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    fun version(@Suppress("UNUSED_PARAMETER") context: Context): String = BuildConfig.VERSION_NAME

    /** Uses a daily cache for automatic checks; a manual check can bypass it with [checkNow]. */
    suspend fun maybe(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val checkedAt = prefs.getLong(CHECKED_AT, 0L)
        val elapsed = System.currentTimeMillis() - checkedAt
        if (elapsed < 0L || elapsed >= CHECK_INTERVAL_MS) {
            save(context, fetch())
        }
        return available(context) != null
    }

    suspend fun checkNow(context: Context): Release? {
        save(context, fetch())
        return available(context)
    }

    fun available(context: Context): Release? = cachedRelease(context)
        ?.takeIf { newer(it.tag, version(context)) }

    fun state(context: Context): State {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return State(
            checked = prefs.getLong(CHECKED_AT, 0L) != 0L,
            release = cachedRelease(context),
        )
    }

    suspend fun fetch(): Release = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(RELEASES_URL)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "NewRearUI/${BuildConfig.VERSION_NAME}")
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("GitHub update check failed (HTTP ${response.code})")
            }
            val body = response.body?.string()
                ?: throw IOException("GitHub returned an empty release response")
            parseRelease(body)
        }
    }

    internal fun parseRelease(body: String): Release {
        val root = try {
            Json.parseToJsonElement(body).jsonObject
        } catch (e: SerializationException) {
            throw IOException("GitHub returned an invalid release response", e)
        } catch (e: IllegalArgumentException) {
            throw IOException("GitHub returned an invalid release response", e)
        }
        fun optional(name: String): String? = (root[name] as? JsonPrimitive)?.contentOrNull
        fun required(name: String): String = optional(name)
            ?.takeIf(String::isNotBlank)
            ?: throw IOException("GitHub release response is missing $name")

        val tag = required("tag_name")
        val url = required("html_url")
        val uri = try {
            URI(url)
        } catch (e: URISyntaxException) {
            throw IOException("GitHub returned an invalid release link", e)
        }
        if (uri.scheme != "https" || uri.host != "github.com" ||
            !uri.path.orEmpty().startsWith("/$REPOSITORY/releases/")
        ) {
            throw IOException("GitHub returned an unexpected release link")
        }
        return Release(
            tag = tag,
            name = optional("name")?.takeIf(String::isNotBlank) ?: tag,
            notes = optional("body").orEmpty(),
            url = url,
        )
    }

    private fun save(context: Context, release: Release) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(CHECKED_AT, System.currentTimeMillis())
            .putString(RELEASE_TAG, release.tag)
            .putString(RELEASE_NAME, release.name)
            .putString(RELEASE_NOTES, release.notes)
            .putString(RELEASE_URL, release.url)
            .apply()
    }

    private fun cachedRelease(context: Context): Release? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val tag = prefs.getString(RELEASE_TAG, null) ?: return null
        val url = prefs.getString(RELEASE_URL, null) ?: return null
        return Release(
            tag = tag,
            name = prefs.getString(RELEASE_NAME, null) ?: tag,
            notes = prefs.getString(RELEASE_NOTES, null).orEmpty(),
            url = url,
        )
    }

    /** Maps the transitional `beta14` release tag to `gamma1` for display; leaves all other tags unchanged. */
    fun displayTag(tag: String): String {
        val trimmed = tag.trim()
        val withoutV = trimmed.replaceFirst(Regex("^v", RegexOption.IGNORE_CASE), "")
        return if (withoutV.equals("beta14", ignoreCase = true)) "gamma1" else trimmed
    }

    /** Compares semver-style versions and release channels (`alpha`, `beta`, and `gamma`-only channel). */
    fun newer(remoteTag: String, local: String): Boolean {
        fun cleanTag(value: String): String =
            value.trim().replaceFirst(Regex("^v", RegexOption.IGNORE_CASE), "")

        fun gammaNumber(value: String): Int? {
            val match = Regex("^gamma[\\s_-]*(\\d*)$", RegexOption.IGNORE_CASE)
                .matchEntire(cleanTag(value))
                ?: return null
            return match.groupValues[1].toIntOrNull() ?: 0
        }

        val localGamma = gammaNumber(local)
        val remoteGamma = gammaNumber(remoteTag)
        // Once on Gamma, accept future Gamma tags only (ignore alpha/beta/numeric).
        if (localGamma != null) {
            return remoteGamma != null && remoteGamma > localGamma
        }

        fun numbers(value: String): List<Int>? {
            val base = cleanTag(value).substringBefore("-").substringBefore("+")
            if (!base.matches(Regex("\\d+(\\.\\d+)*"))) return null
            return base.split(".").map { it.toIntOrNull() ?: return null }
        }

        fun compareNumbers(remote: List<Int>, current: List<Int>): Int {
            for (i in 0 until maxOf(remote.size, current.size)) {
                val a = remote.getOrElse(i) { 0 }
                val b = current.getOrElse(i) { 0 }
                if (a != b) return a.compareTo(b)
            }
            return 0
        }

        val remoteNumbers = numbers(remoteTag)
        val localNumbers = numbers(local)
        if (remoteNumbers != null && localNumbers != null) {
            return compareNumbers(remoteNumbers, localNumbers) > 0
        }
        if (remoteGamma != null) return true
        if (remoteNumbers != null) return true
        if (localNumbers != null) return false

        fun betaRank(value: String): Int? {
            val match = Regex("^(alpha|beta)[\\s_-]*(\\d*)$", RegexOption.IGNORE_CASE)
                .matchEntire(cleanTag(value))
                ?: return null
            val series = if (match.groupValues[1].equals("alpha", ignoreCase = true)) 0 else 1
            val number = match.groupValues[2].toIntOrNull() ?: 0
            return series * 1_000_000 + number
        }

        val localRank = betaRank(local) ?: return false
        val remoteRank = betaRank(remoteTag) ?: return false
        return remoteRank > localRank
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
