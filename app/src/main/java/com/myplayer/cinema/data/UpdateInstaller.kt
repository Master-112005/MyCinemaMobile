package com.myplayer.cinema.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class InstallOutcome(
    val started: Boolean,
    val mode: String, // native | permission | blocked | none | error
    val error: String? = null,
)

/**
 * Downloads a release APK, checks that it belongs to this app and is signed by
 * the same key, then hands it to Android's package installer.
 */
object UpdateInstaller {
    private class Blocked(val reason: String, message: String) : Exception(message)
    private sealed interface DownloadResult {
        data class Ready(val file: File) : DownloadResult
        data class Failed(val outcome: InstallOutcome) : DownloadResult
    }

    fun openInBrowser(context: Context, url: String) {
        if (url.isBlank()) return
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun openUnknownSourcesSettings(context: Context) {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startActivity(intent)
        } catch (_: Exception) {
            // Some OEM builds hide the screen; the installer still prompts later.
        }
    }

    suspend fun downloadAndInstall(
        context: Context,
        release: UpdateRelease,
        onProgress: (Int) -> Unit,
    ): InstallOutcome {
        if (release.apkUrl.isBlank()) {
            return InstallOutcome(false, "none", "This release has no APK attached.")
        }
        if (!context.packageManager.canRequestPackageInstalls()) {
            openUnknownSourcesSettings(context)
            return InstallOutcome(
                false,
                "permission",
                "Allow installs from MyCinema in the settings screen, then tap Install update again.",
            )
        }

        val cacheDir = File(context.cacheDir, "mycinema-updates").apply { mkdirs() }
        val target = File(cacheDir, apkNameFor(release.apkName, release.apkUrl))
        val result: DownloadResult = withContext(Dispatchers.IO) {
            try {
                cacheDir.listFiles()?.forEach { stale -> if (stale.name != target.name) stale.delete() }
                downloadFile(release.apkUrl, target) { percent ->
                    Handler(Looper.getMainLooper()).post { onProgress(percent) }
                }
                verifyUpdate(context, target)
                DownloadResult.Ready(target)
            } catch (blocked: Blocked) {
                target.delete()
                DownloadResult.Failed(
                    InstallOutcome(false, "blocked", blocked.message ?: "Android blocked this update."),
                )
            } catch (error: Exception) {
                target.delete()
                DownloadResult.Failed(
                    InstallOutcome(false, "error", "Could not install the update: ${error.message ?: "download failed"}"),
                )
            }
        }

        return when (result) {
            is DownloadResult.Failed -> result.outcome
            is DownloadResult.Ready -> withContext(Dispatchers.Main) {
                try {
                    openInstaller(context, result.file)
                    onProgress(100)
                    InstallOutcome(true, "native")
                } catch (error: Exception) {
                    result.file.delete()
                    InstallOutcome(false, "error", "Could not open the installer: ${error.message ?: "unknown error"}")
                }
            }
        }
    }

    private fun verifyUpdate(context: Context, apk: File) {
        val manager = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val installed = manager.getPackageInfo(context.packageName, flags)
        val archive = manager.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: throw Blocked("invalid", "the download is not a valid APK")

        if (archive.packageName != context.packageName) {
            throw Blocked("package", "the downloaded file belongs to a different app, not MyCinema")
        }
        if (versionCodeOf(archive) < versionCodeOf(installed)) {
            throw Blocked("downgrade", "the downloaded build is older than the installed app")
        }
        val current = signerDigests(installed)
        val next = signerDigests(archive)
        if (current.isNotEmpty() && next.isNotEmpty() && current != next) {
            throw Blocked(
                "signature",
                "This update was signed with a different key, so Android will not install it over the " +
                    "current copy. Uninstall MyCinema once, install the APK from GitHub, and later " +
                    "updates will install normally.",
            )
        }
    }

    private fun versionCodeOf(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()

    private fun signerDigests(info: PackageInfo?): Set<String> {
        if (info == null) return emptySet()
        val signing = info.signingInfo ?: return emptySet()
        val signatures = signing.apkContentsSigners ?: return emptySet()
        return signatures.mapTo(mutableSetOf()) { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
                .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
        }
    }

    private fun openInstaller(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun downloadFile(urlString: String, target: File, onProgress: (Int) -> Unit) {
        val temp = File(target.parentFile, target.name + ".part")
        temp.delete()
        val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "MyCinema-Mobile")
        }
        try {
            connection.connect()
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("download failed with HTTP ${connection.responseCode}")
            }
            val total = connection.contentLength.toLong()
            var read = 0L
            var lastPercent = -1
            connection.inputStream.use { input ->
                FileOutputStream(temp).use { output ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        read += count
                        if (total > 0) {
                            val percent = ((read * 100) / total).toInt().coerceIn(0, 100)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(percent)
                            }
                        }
                    }
                }
            }
            if (read <= 0L) throw IllegalStateException("downloaded an empty file")
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        } catch (error: Exception) {
            temp.delete()
            throw error
        } finally {
            connection.disconnect()
        }
    }

    private fun apkNameFor(requested: String, urlString: String): String {
        val candidate = requested.ifBlank { urlString.substringAfterLast('/') }
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        return if (candidate.lowercase().endsWith(".apk")) candidate else "mycinema-update.apk"
    }
}
