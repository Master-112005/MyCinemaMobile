package com.myplayer.cinema.data

import android.content.Context
import com.myplayer.cinema.BuildConfig
import com.myplayer.cinema.util.cleanVersion
import com.myplayer.cinema.util.compareVersions
import com.myplayer.cinema.util.isNewer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

/**
 * Update checks against the GitHub release feed. This is the only network call
 * in the app; it sends no identifiers and can be switched off in Settings.
 */
class UpdateRepository(context: Context, private val store: Store) {
    private val appContext = context.applicationContext
    private var inflight: kotlinx.coroutines.Deferred<UpdateResult>? = null
    private val checkLock = Any()

    val currentVersion: String get() = BuildConfig.VERSION_NAME

    fun cachedRelease(): UpdateRelease? {
        val state = store.loadUpdateCache() ?: return null
        val release = UpdateRelease.fromJson(state.optJSONObject("release")) ?: return null
        return release.copy(checkedAt = state.optLong("checkedAt", 0L))
    }

    fun dismissRelease(version: String) = store.dismissVersion(version)

    fun isDismissed(version: String): Boolean {
        val dismissed = store.dismissedVersion()
        if (dismissed.isEmpty()) return false
        return compareVersions(version, dismissed) == 0
    }

    suspend fun checkForUpdates(force: Boolean = false): UpdateResult = withContext(Dispatchers.IO) {
        val state = store.loadUpdateCache()
        val checkedAt = state?.optLong("checkedAt", 0L) ?: 0L
        val cached = UpdateRelease.fromJson(state?.optJSONObject("release"))
        val cachedError = state?.optString("error")?.takeIf { it.isNotBlank() && it != "null" }
        val fresh = checkedAt > 0L && System.currentTimeMillis() - checkedAt < UPDATE_INTERVAL
        if (!force && fresh) {
            return@withContext UpdateResult(
                ok = cachedError.isNullOrBlank(),
                release = cached,
                available = cached != null && isNewer(cached.version, currentVersion),
                error = cachedError,
                fromCache = true,
            )
        }

        try {
            val release = readFeed()
            store.saveUpdateCache(System.currentTimeMillis(), release, null)
            UpdateResult(
                ok = true,
                release = release,
                available = release != null && isNewer(release.version, currentVersion),
                error = null,
                fromCache = false,
            )
        } catch (error: Exception) {
            val message = if (error is SocketTimeoutException) {
                "The update server took too long to answer."
            } else {
                "Could not reach the update server."
            }
            // Do not start the six-hour window on a failure: an offline launch
            // should not hide a new build until tomorrow.
            store.saveUpdateCache(checkedAt, cached, message)
            UpdateResult(
                ok = false,
                release = cached,
                available = false,
                error = message,
                fromCache = false,
            )
        }
    }

    private fun readFeed(): UpdateRelease? {
        val api = fetchJson(UPDATE_API, "application/vnd.github+json") ?: return null
        return normalise(api)
    }

    private fun fetchJson(url: String, accept: String): JSONObject? {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", "MyCinema-Mobile")
            useCaches = false
        }
        try {
            val code = connection.responseCode
            if (code == 404) return null
            if (code !in 200..299) throw IOException("HTTP $code")
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            return JSONObject(body)
        } finally {
            connection.disconnect()
        }
    }

    private fun normalise(raw: JSONObject): UpdateRelease? {
        val tagName = raw.optString("tag_name")
        if (tagName.isNotBlank()) {
            // A GitHub release object (api.github.com/repos/.../releases/latest).
            val version = cleanVersion(tagName)
            if (version.isEmpty()) return null
            var apkUrl = ""
            var apkName = ""
            var size = 0L
            val assets = raw.optJSONArray("assets")
            if (assets != null) {
                for (index in 0 until assets.length()) {
                    val asset = assets.optJSONObject(index) ?: continue
                    val name = asset.optString("name")
                    val url = asset.optString("browser_download_url")
                    if (name.endsWith(".apk", ignoreCase = true) || url.substringBefore('?').endsWith(".apk", ignoreCase = true)) {
                        apkUrl = url
                        apkName = name
                        size = asset.optLong("size", 0L)
                        break
                    }
                }
            }
            return UpdateRelease(
                version = version,
                tag = tagName,
                notes = raw.optString("body").trim(),
                publishedAt = raw.optString("published_at"),
                page = raw.optString("html_url"),
                apkUrl = apkUrl,
                apkName = apkName,
                size = size,
                source = "github",
            )
        }

        // update.json, attached to every release by the CI workflow.
        val version = cleanVersion(raw.optString("version").ifBlank { raw.optString("tag") })
        if (version.isEmpty()) return null
        val apkUrl = raw.optString("apkUrl").ifBlank { raw.optString("apk_url") }.ifBlank { raw.optString("url") }
        return UpdateRelease(
            version = version,
            tag = raw.optString("tag").ifBlank { "v$version" },
            notes = raw.optString("notes").ifBlank { raw.optString("body") }.trim(),
            publishedAt = raw.optString("publishedAt").ifBlank { raw.optString("published_at") },
            page = raw.optString("page"),
            apkUrl = apkUrl,
            apkName = raw.optString("apkName").ifBlank { raw.optString("apk") }.ifBlank { fileNameFromUrl(apkUrl) },
            size = raw.optLong("size", 0L),
            source = "manifest",
        )
    }

    private fun fileNameFromUrl(url: String): String = url.substringBefore('?').substringAfterLast('/')

    companion object {
        const val REPO = "Master-112005/MyCinemaMobile"
        const val UPDATE_API = "https://api.github.com/repos/$REPO/releases/latest"
        const val UPDATE_FEED = "https://github.com/$REPO/releases/latest/download/update.json"
        const val UPDATE_INTERVAL = 6 * 60 * 60 * 1000L
        private const val TIMEOUT_MS = 9000
    }
}
