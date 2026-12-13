package com.myplayer.cinema.media

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Base64
import android.util.Size
import androidx.activity.result.ActivityResult
import androidx.core.content.ContextCompat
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
                    for (id in folderIds) {
                        val uri = runCatching { Uri.parse(id) }.getOrNull() ?: continue
                        scanTree(uri, videos)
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

    private fun scanTree(treeUri: Uri, out: JSArray) {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return
        val folderName = root.name ?: "Folder"
        val seen = HashSet<String>()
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
            val file = File(path)
            if (file.isFile && file.canRead()) {
                call.resolve(JSObject().put("path", file.absolutePath))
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

        background {
            try {
                val uri = Uri.parse(uriString)
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("cannot open $uriString")
                input.use { source ->
                    FileOutputStream(target).use { sink -> source.copyTo(sink, 1 shl 16) }
                }
                call.resolve(JSObject().put("path", target.absolutePath))
            } catch (error: Exception) {
                call.reject("could not open this video", error)
            }
        }
    }

    private fun cacheFileFor(id: String, uriString: String): File {
        val extension = uriString
            .substringAfterLast('.', "")
            .takeIf { it.length in 1..5 && it.all { char -> char.isLetterOrDigit() } }
            ?: "mp4"
        val name = "v_" + Integer.toHexString(id.hashCode()) + "." + extension
        return File(streamCache, name)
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

    // ---------------------------------------------------------------- helpers

    private fun background(block: () -> Unit) {
        Thread(block, "mycinema-media").start()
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
