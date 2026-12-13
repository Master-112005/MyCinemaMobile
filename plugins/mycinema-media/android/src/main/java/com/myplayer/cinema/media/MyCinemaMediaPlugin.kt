package com.myplayer.cinema.media

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.util.Size
import androidx.activity.result.ActivityResult
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import com.getcapacitor.JSArray
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.ActivityCallback
import com.getcapacitor.annotation.CapacitorPlugin
import com.getcapacitor.annotation.Permission
import com.getcapacitor.annotation.PermissionCallback
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * MyCinema's bridge to the device's video library.
 *
 * Two sources exist:
 *
 *  1. MediaStore — every video the user has on the device, grouped by the
 *     folder Android assigned it. This is the zero-setup path and needs the
 *     READ_MEDIA_VIDEO permission (Android 13+) or READ_EXTERNAL_STORAGE.
 *  2. SAF trees — folders the user explicitly added through the system folder
 *     picker. No permission prompt, and the grant survives reboots.
 *
 * The WebView cannot play `content://` URIs, so `prepareStream` resolves an
 * item to something it *can* play: a real file path served through Capacitor's
 * local server, or a copy in the app cache when no path is available.
 */
@CapacitorPlugin(
    name = "MyCinemaMedia",
    permissions = [
        Permission(alias = "media", strings = [Manifest.permission.READ_MEDIA_VIDEO]),
        Permission(alias = "storage", strings = [Manifest.permission.READ_EXTERNAL_STORAGE])
    ]
)
class MyCinemaMediaPlugin : Plugin() {

    companion object {
        private const val PREFS = "mycinema_media"
        private const val KEY_FOLDERS = "folders"
        private const val TREE_DEPTH = 8
        private const val THUMB_WIDTH = 480
        private const val THUMB_HEIGHT = 270
        private const val THUMB_QUALITY = 78

        private val VIDEO_EXTENSIONS = setOf(
            "mp4", "m4v", "mkv", "webm", "mov", "avi", "wmv", "flv", "ts", "m2ts",
            "mpg", "mpeg", "3gp", "ogv", "ogm", "divx", "vob", "f4v", "rmvb", "asf", "mts"
        )
    }

    private val prefs by lazy {
        context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
    }

    private val streamCache: File by lazy {
        File(context.cacheDir, "mycinema-streams").apply { mkdirs() }
    }

    // A small pool keeps a screenful of poster thumbnails from spawning a
    // thread each and competing with playback for CPU.
    private val worker = java.util.concurrent.Executors.newFixedThreadPool(4) { runnable ->
        Thread(runnable, "mycinema-media").apply { isDaemon = true }
    }

    private val updateCache: File by lazy {
        File(context.cacheDir, "mycinema-updates").apply { mkdirs() }
    }

    // ---------------------------------------------------------------- permissions

    private fun aliasForPlatform(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) "media" else "storage"

    private fun hasMediaAccess(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun accessState(): JSObject = JSObject().apply {
        put("granted", hasMediaAccess())
        put("sdk", Build.VERSION.SDK_INT)
    }

    /** Ask for library access. Safe to call on every launch. */
    @PluginMethod
    fun requestAccess(call: PluginCall) {
        if (hasMediaAccess()) {
            call.resolve(accessState())
            return
        }
        requestPermissionForAlias(aliasForPlatform(), call, "accessCallback")
    }

    @PermissionCallback
    fun accessCallback(call: PluginCall) {
        call.resolve(accessState())
    }

    // ---------------------------------------------------------------- listing

    /** Folders the user added explicitly. Empty means "everything on the device". */
    @PluginMethod
    fun listFolders(call: PluginCall) {
        call.resolve(JSObject().put("folders", foldersArray()))
    }

    @PluginMethod
    fun listVideos(call: PluginCall) {
        val folderIds = call.getArray("folderIds")?.toList<String>() ?: emptyList()
        background {
            try {
                val videos = JSArray()
                if (folderIds.isEmpty()) {
                    if (!hasMediaAccess()) {
                        call.reject("permission denied: MyCinema needs access to videos on this device.")
                        return@background
                    }
                    queryMediaStore(videos)
                } else {
                    // Share the seen set across trees: adding a folder that is
                    // nested inside another would otherwise list its videos twice.
                    val seen = HashSet<String>()
                    for (id in folderIds) {
                        val uri = runCatching { Uri.parse(id) }.getOrNull() ?: continue
                        scanTree(uri, videos, seen)
                    }
                }
                call.resolve(JSObject().put("videos", videos))
            } catch (error: Exception) {
                call.reject("could not list videos", error)
            }
        }
    }

    private fun queryMediaStore(out: JSArray) {
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.BUCKET_ID,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.DATA,
            MediaStore.Video.Media.DATE_MODIFIED
        )
        val order =
            "${MediaStore.Video.Media.BUCKET_DISPLAY_NAME} ASC, ${MediaStore.Video.Media.DISPLAY_NAME} ASC"

        context.contentResolver
            .query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, projection, null, null, order)
            ?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val bucketIdColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_ID)
                val bucketColumn =
                    cursor.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                val durationColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val widthColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
                val heightColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)
                val dataColumn = cursor.getColumnIndex(MediaStore.Video.Media.DATA)
                val modifiedColumn = cursor.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idColumn)
                    val name = cursor.getString(nameColumn) ?: "Video $id"
                    val contentUri =
                        ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)

                    out.put(JSObject().apply {
                        put("id", id)
                        put("filename", name)
                        put("title", titleOf(name))
                        put("folder", cursor.getString(bucketColumn) ?: "Videos")
                        put("folderId", cursor.getString(bucketIdColumn) ?: "")
                        put("path", if (dataColumn >= 0) cursor.getString(dataColumn) ?: "" else "")
                        put("uri", contentUri.toString())
                        put("duration", cursor.getLong(durationColumn) / 1000.0)
                        put("size", cursor.getLong(sizeColumn))
                        put("width", cursor.getInt(widthColumn))
                        put("height", cursor.getInt(heightColumn))
                        put("modified", cursor.getLong(modifiedColumn) * 1000L)
                    })
                }
            }
    }

    private fun scanTree(treeUri: Uri, out: JSArray, seen: MutableSet<String>) {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return
        val folderName = root.name ?: "Folder"
        walk(root, treeUri.toString(), folderName, out, seen, 0)
    }

    private fun walk(
        dir: DocumentFile,
        folderId: String,
        folderName: String,
        out: JSArray,
        seen: MutableSet<String>,
        depth: Int
    ) {
        if (depth > TREE_DEPTH) return
        val children = try {
            dir.listFiles()
        } catch (_: Exception) {
            return
        }

        for (child in children) {
            if (child.isDirectory) {
                walk(child, folderId, folderName, out, seen, depth + 1)
                continue
            }
            if (!child.isFile) continue

            val name = child.name ?: continue
            val mime = child.type ?: ""
            if (!mime.startsWith("video/") && !isVideoName(name)) continue

            val uri = child.uri.toString()
            if (!seen.add(uri)) continue

            out.put(JSObject().apply {
                put("id", uri)
                put("filename", name)
                put("title", titleOf(name))
                put("folder", folderName)
                put("folderId", folderId)
                put("path", "")
                put("uri", uri)
                put("duration", 0)
                put("size", child.length())
                put("width", 0)
                put("height", 0)
                put("modified", child.lastModified())
            })
        }
    }

    // ---------------------------------------------------------------- folders

    @PluginMethod
    fun chooseFolders(call: PluginCall) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        }
        startActivityForResult(call, intent, "folderPicked")
    }

    @ActivityCallback
    fun folderPicked(call: PluginCall?, result: ActivityResult) {
        if (call == null) return
        if (result.resultCode != Activity.RESULT_OK) {
            call.resolve(JSObject().put("folders", foldersArray()))
            return
        }
        val uri = result.data?.data
        if (uri == null) {
            call.reject("no folder selected")
            return
        }
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: SecurityException) {
            // Some providers hand out a non-persistable grant; the folder still
            // works for this session.
        }
        val trees = savedTrees().toMutableSet()
        trees.add(uri.toString())
        prefs.edit().putStringSet(KEY_FOLDERS, trees).apply()
        call.resolve(JSObject().put("folders", foldersArray()))
    }

    @PluginMethod
    fun removeFolder(call: PluginCall) {
        val folderId = call.getString("folderId") ?: run {
            call.reject("folderId is required")
            return
        }
        val trees = savedTrees().toMutableSet()
        if (trees.remove(folderId)) {
            prefs.edit().putStringSet(KEY_FOLDERS, trees).apply()
            runCatching {
                context.contentResolver.releasePersistableUriPermission(
                    Uri.parse(folderId),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
        call.resolve(JSObject().put("folders", foldersArray()))
    }

    private fun savedTrees(): Set<String> = prefs.getStringSet(KEY_FOLDERS, emptySet()) ?: emptySet()

    private fun foldersArray(): JSArray {
        val folders = JSArray()
        for (tree in savedTrees()) {
            val uri = runCatching { Uri.parse(tree) }.getOrNull() ?: continue
            val name = DocumentFile.fromTreeUri(context, uri)?.name ?: "Folder"
            folders.put(JSObject().apply {
                put("id", tree)
                put("name", name)
                put("path", name)
                put("uri", tree)
            })
        }
        return folders
    }

    // ---------------------------------------------------------------- playback

    /**
     * Resolve a playable URL for one item.
     *
     * Returns `{ path }`, which the web layer turns into a Capacitor
     * `_capacitor_file_` URL — instant seeking, no copy — or a cached copy when
     * the item only exists as a `content://` document.
     */
    @PluginMethod
    fun prepareStream(call: PluginCall) {
        val path = call.getString("path")
        val uriString = call.getString("uri")

        if (!path.isNullOrBlank()) {
            readablePath(File(path))?.let { direct ->
                call.resolve(JSObject().put("path", direct))
                return
            }
        }

        if (uriString.isNullOrBlank()) {
            call.reject("uri or path is required")
            return
        }

        val target = cacheFileFor(call.getString("id") ?: uriString, uriString)
        if (target.isFile && target.length() > 0L) {
            call.resolve(JSObject().put("path", target.absolutePath))
            return
        }

        // A SAF document that lives on local storage usually maps straight to a
        // real file. Serving that path means playback starts immediately
        // instead of waiting for a full copy of the video.
        directPathFor(Uri.parse(uriString))?.let { direct ->
            call.resolve(JSObject().put("path", direct))
            return
        }

        background {
            // Write to a .part file and rename at the end: an interrupted copy
            // must not leave a truncated video that looks cache-complete.
            val temp = File(target.parentFile, target.name + ".part")
            try {
                temp.delete()
                val uri = Uri.parse(uriString)
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("cannot open $uriString")
                input.use { source ->
                    FileOutputStream(temp).use { sink -> source.copyTo(sink, 1 shl 16) }
                }
                if (temp.length() <= 0L) throw IllegalStateException("copied an empty file")
                if (target.exists()) target.delete()
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
                call.resolve(JSObject().put("path", target.absolutePath))
            } catch (error: Exception) {
                temp.delete()
                call.reject("could not open this video", error)
            }
        }
    }

    /**
     * A path is only useful if the WebView's local server can actually open it.
     * `canRead()` passes on Android 13+ even when the FUSE layer will refuse the
     * read, so probe one byte before trusting the path.
     */
    private fun readablePath(file: File): String? {
        if (!file.isFile || !file.canRead()) return null
        return runCatching {
            java.io.FileInputStream(file).use { it.read() }
            file.absolutePath
        }.getOrNull()
    }

    /**
     * Best-effort map from a `content://` document to a readable file path.
     *
     * SAF document ids for local storage look like `primary:Movies/foo.mp4`
     * (or `raw:/storage/...` from the Downloads provider). When the file is
     * readable — which it is for local media with the storage permission — the
     * WebView can play it without any copy. Cloud providers return null and
     * fall back to the cached copy.
     */
    private fun directPathFor(uri: Uri): String? {
        val candidate = when (uri.scheme) {
            "file" -> uri.path
            "content" -> {
                val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
                    ?: return null
                when {
                    docId.startsWith("raw:") -> docId.substring(4)
                    docId.startsWith("msd:") -> null
                    !docId.contains(':') -> null
                    else -> {
                        val volume = docId.substringBefore(':')
                        val tail = docId.substringAfter(':')
                        if (volume == "primary") {
                            File(Environment.getExternalStorageDirectory(), tail).absolutePath
                        } else {
                            "/storage/$volume/$tail"
                        }
                    }
                }
            }
            else -> null
        } ?: return null

        val file = File(candidate)
        return readablePath(file)
    }

    private fun cacheFileFor(id: String, uriString: String): File {
        val extension = uriString
            .substringAfterLast('.', "")
            .takeIf { it.length in 1..5 && it.all { char -> char.isLetterOrDigit() } }
            ?: "mp4"
        // hashCode() can collide; a truncated SHA-256 of the stable item URI is
        // effectively unique, so two videos can never share a cache file.
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(id.toByteArray())
            .take(8)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
        return File(streamCache, "v_$digest.$extension")
    }

    /** MediaStore thumbnail as a JPEG data URL. Falls back to the web layer. */
    @PluginMethod
    fun getThumbnail(call: PluginCall) {
        val uriString = call.getString("uri")
        if (uriString.isNullOrBlank()) {
            call.reject("uri is required")
            return
        }

        background {
            try {
                val uri = Uri.parse(uriString)
                val bitmap: Bitmap? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    context.contentResolver.loadThumbnail(
                        uri,
                        Size(THUMB_WIDTH, THUMB_HEIGHT),
                        null
                    )
                } else {
                    @Suppress("DEPRECATION")
                    MediaStore.Video.Thumbnails.getThumbnail(
                        context.contentResolver,
                        ContentUris.parseId(uri),
                        MediaStore.Video.Thumbnails.MINI_KIND,
                        null
                    )
                }

                if (bitmap == null) {
                    call.reject("no thumbnail available")
                    return@background
                }

                val bytes = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, THUMB_QUALITY, bytes)
                bitmap.recycle()
                val encoded = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
                call.resolve(JSObject().put("dataUrl", "data:image/jpeg;base64,$encoded"))
            } catch (error: Exception) {
                call.reject("thumbnail failed", error)
            }
        }
    }

    // ---------------------------------------------------------------- updates

    /**
     * Download an APK and hand it to the system installer.
     *
     * Progress arrives as `updateProgress` events (`{ percent }`). The call
     * resolves with `{ started: true }` once the installer is in front of the
     * app, `{ needsPermission: true }` when Android's unknown-apps switch is
     * off, or `{ blocked: true, reason, error }` when the APK cannot be
     * installed. Real failures are rejected so the web layer can fall back to a
     * browser download.
     */
    @PluginMethod
    fun installUpdate(call: PluginCall) {
        val urlString = call.getString("url")
        if (urlString.isNullOrBlank()) {
            call.reject("url is required")
            return
        }

        // Android 8+ gates APK installs behind a per-app switch. If it is off,
        // open the right settings screen instead of downloading 5 MB that the
        // installer will silently refuse.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            openUnknownSourcesSettings()
            call.resolve(JSObject().put("started", false).put("needsPermission", true))
            return
        }

        val fileName = apkNameFor(call.getString("name") ?: "", urlString)

        background {
            val target = File(updateCache, fileName)
            try {
                // Remove older downloads, but never the APK the system installer
                // may still be streaming.
                updateCache.listFiles()?.forEach { stale ->
                    if (stale.name != target.name) stale.delete()
                }
                downloadFile(urlString, target) { percent -> emitUpdateProgress(percent) }
                verifyUpdate(target)
                emitUpdateProgress(100)
                // Launch the installer on the main thread: some OEM builds
                // mis-handle startActivity from a worker thread.
                Handler(Looper.getMainLooper()).post {
                    try {
                        openInstaller(target)
                        call.resolve(JSObject().put("started", true))
                    } catch (error: Exception) {
                        target.delete()
                        call.reject("could not open the installer", error)
                    }
                }
            } catch (blocked: UpdateBlockedException) {
                target.delete()
                call.resolve(
                    JSObject()
                        .put("started", false)
                        .put("blocked", true)
                        .put("reason", blocked.reason)
                        .put("error", blocked.message ?: "Android blocked this update")
                )
            } catch (error: Exception) {
                target.delete()
                call.reject("could not install the update", error)
            }
        }
    }

    private class UpdateBlockedException(val reason: String, message: String) : Exception(message)

    /** Reject obviously un-installable APKs before the system dialog appears. */
    private fun verifyUpdate(apk: File) {
        val manager = context.packageManager
        val flags = packageInfoFlags()
        val installed = manager.getPackageInfo(context.packageName, flags)
        val archive = manager.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: throw UpdateBlockedException("invalid", "the download is not a valid APK")

        if (archive.packageName != context.packageName) {
            throw UpdateBlockedException(
                "package",
                "the downloaded file belongs to a different app, not MyCinema"
            )
        }

        if (versionCodeOf(archive) < versionCodeOf(installed)) {
            throw UpdateBlockedException("downgrade", "the downloaded build is older than the installed app")
        }

        val current = signerDigests(installed)
        val next = signerDigests(archive)
        if (current.isNotEmpty() && next.isNotEmpty() && current != next) {
            throw UpdateBlockedException(
                "signature",
                "This update was signed with a different key, so Android will not " +
                    "install it over the current copy. Uninstall MyCinema once, install " +
                    "the APK from GitHub, and later updates will install normally."
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun packageInfoFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }

    @Suppress("DEPRECATION")
    private fun versionCodeOf(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun signerDigests(info: PackageInfo?): Set<String> {
        if (info == null) return emptySet()
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo ?: return emptySet()
            signing.apkContentsSigners
        } else {
            info.signatures ?: return emptySet()
        }
        return signatures.mapTo(mutableSetOf()) { signature ->
            MessageDigest.getInstance("SHA-256")
                .digest(signature.toByteArray())
                .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
        }
    }

    private fun openUnknownSourcesSettings() {
        try {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                )
            } else {
                Intent(Settings.ACTION_SECURITY_SETTINGS)
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (_: Exception) {
            // Some OEM builds hide the screen; the installer still prompts.
        }
    }

    private fun emitUpdateProgress(percent: Int) {
        val data = JSObject().put("percent", percent)
        if (Looper.myLooper() == Looper.getMainLooper()) {
            notifyListeners("updateProgress", data)
        } else {
            Handler(Looper.getMainLooper()).post { notifyListeners("updateProgress", data) }
        }
    }

    private fun openInstaller(apk: File) {
        val authority = context.packageName + ".fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun downloadFile(urlString: String, target: File, onProgress: (Int) -> Unit) {
        target.parentFile?.mkdirs()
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
                FileOutputStream(target).use { output ->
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
        } finally {
            connection.disconnect()
        }
    }

    private fun apkNameFor(requested: String, urlString: String): String {
        val candidate = requested
            .ifBlank { urlString.substringAfterLast('/') }
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        return if (candidate.lowercase().endsWith(".apk")) candidate else "mycinema-update.apk"
    }

    // ---------------------------------------------------------------- helpers

    private fun background(block: () -> Unit) {
        try {
            worker.execute(block)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // The plugin is being torn down; there is nobody left to answer.
        }
    }

    override fun handleOnDestroy() {
        worker.shutdownNow()
        super.handleOnDestroy()
    }

    private fun titleOf(filename: String): String {
        val withoutExtension = filename.substringBeforeLast('.', filename)
        return withoutExtension.replace('_', ' ').trim().ifEmpty { filename }
    }

    private fun isVideoName(name: String): Boolean {
        val extension = name.substringAfterLast('.', "").lowercase()
        return extension.isNotEmpty() && VIDEO_EXTENSIONS.contains(extension)
    }
}
