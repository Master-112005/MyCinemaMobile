package com.myplayer.cinema.data

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.core.content.ContextCompat
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest

class PermissionDeniedException(message: String) : Exception(message)

/**
 * The device's video library. Two sources exist:
 *
 *  1. MediaStore: every video on the device, grouped by the folder Android
 *     assigned it. Used when the user has not added explicit folders.
 *  2. SAF trees: folders the user picked through the system folder picker.
 *     No broad storage permission is needed and the grant survives reboots.
 */
class MediaRepository(
    context: Context,
    private val store: Store,
) {
    private val appContext = context.applicationContext
    private val resolver get() = appContext.contentResolver
    private val thumbCache = LruCache<String, ImageBitmap>(48)
    private val streamCache: File by lazy {
        File(appContext.cacheDir, "mycinema-streams").apply { mkdirs() }
    }

    // -------------------------------------------------------- permissions

    fun mediaPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    fun hasMediaAccess(): Boolean =
        ContextCompat.checkSelfPermission(appContext, mediaPermission()) == PackageManager.PERMISSION_GRANTED

    // ------------------------------------------------------------ folders

    fun listFolders(): List<FolderInfo> {
        val trees = store.loadFolderTrees()
        return trees.mapNotNull { tree ->
            val uri = runCatching { Uri.parse(tree) }.getOrNull() ?: return@mapNotNull null
            val name = runCatching { DocumentFile.fromTreeUri(appContext, uri)?.name }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: "Folder"
            FolderInfo(id = tree, name = name, path = name)
        }
    }

    /** Persists the tree grant and returns the updated folder list. */
    fun addFolder(treeUri: Uri): List<FolderInfo> {
        try {
            resolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (_: SecurityException) {
            try {
                resolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                // Read-only or non-persistable providers still work for this session.
            }
        }
        val trees = store.loadFolderTrees().toMutableList()
        val id = treeUri.toString()
        if (id !in trees) trees.add(id)
        store.saveFolderTrees(trees)
        return listFolders()
    }

    fun removeFolder(folderId: String): List<FolderInfo> {
        val trees = store.loadFolderTrees().toMutableList()
        if (trees.remove(folderId)) {
            store.saveFolderTrees(trees)
            runCatching {
                resolver.releasePersistableUriPermission(
                    Uri.parse(folderId),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
        }
        return listFolders()
    }

    // ------------------------------------------------------------ listing

    suspend fun listVideos(folders: List<FolderInfo>): List<VideoItem> = withContext(Dispatchers.IO) {
        val videos = ArrayList<VideoItem>()
        if (folders.isEmpty()) {
            if (!hasMediaAccess()) throw PermissionDeniedException("permission denied")
            queryMediaStore(videos)
        } else {
            // Share the seen set across trees so a nested folder is listed once.
            val seen = HashSet<String>()
            for (folder in folders) {
                val uri = runCatching { Uri.parse(folder.id) }.getOrNull() ?: continue
                scanTree(uri, videos, seen)
            }
        }
        videos.sortWith { a, b ->
            val byFolder = a.folder.compareTo(b.folder, ignoreCase = true)
            if (byFolder != 0) byFolder else com.myplayer.cinema.util.naturalCompare(a.title, b.title)
        }
        videos
    }

    private fun queryMediaStore(out: MutableList<VideoItem>) {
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
            MediaStore.Video.Media.DATE_MODIFIED,
        )
        val order =
            "${MediaStore.Video.Media.BUCKET_DISPLAY_NAME} ASC, ${MediaStore.Video.Media.DISPLAY_NAME} ASC"

        val cursor = runCatching {
            resolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, projection, null, null, order)
        }.getOrNull() ?: return

        cursor.use { c ->
            val idColumn = c.getColumnIndex(MediaStore.Video.Media._ID)
            val nameColumn = c.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
            val bucketIdColumn = c.getColumnIndex(MediaStore.Video.Media.BUCKET_ID)
            val bucketColumn = c.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
            val durationColumn = c.getColumnIndex(MediaStore.Video.Media.DURATION)
            val sizeColumn = c.getColumnIndex(MediaStore.Video.Media.SIZE)
            val widthColumn = c.getColumnIndex(MediaStore.Video.Media.WIDTH)
            val heightColumn = c.getColumnIndex(MediaStore.Video.Media.HEIGHT)
            val dataColumn = c.getColumnIndex(MediaStore.Video.Media.DATA)
            val modifiedColumn = c.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED)
            if (idColumn < 0) return

            while (c.moveToNext()) {
                val id = c.getLong(idColumn)
                val name = if (nameColumn >= 0) c.getString(nameColumn) ?: "Video $id" else "Video $id"
                val contentUri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                val folder = (if (bucketColumn >= 0) c.getString(bucketColumn) else null)
                    ?.takeIf { it.isNotBlank() } ?: "Videos"
                out.add(
                    VideoItem(
                        id = "n$id",
                        nativeId = id,
                        title = com.myplayer.cinema.util.titleOf(name),
                        filename = name,
                        folder = folder,
                        folderId = (if (bucketIdColumn >= 0) c.getString(bucketIdColumn) else null) ?: "",
                        path = (if (dataColumn >= 0) c.getString(dataColumn) else null) ?: "",
                        uri = contentUri.toString(),
                        durationSec = (if (durationColumn >= 0) c.getLong(durationColumn) else 0L) / 1000.0,
                        size = if (sizeColumn >= 0) c.getLong(sizeColumn) else 0L,
                        width = if (widthColumn >= 0) c.getInt(widthColumn) else 0,
                        height = if (heightColumn >= 0) c.getInt(heightColumn) else 0,
                        modified = (if (modifiedColumn >= 0) c.getLong(modifiedColumn) else 0L) * 1000L,
                    ),
                )
            }
        }
    }

    private fun scanTree(treeUri: Uri, out: MutableList<VideoItem>, seen: MutableSet<String>) {
        val root = DocumentFile.fromTreeUri(appContext, treeUri) ?: return
        val folderName = root.name?.takeIf { it.isNotBlank() } ?: "Folder"
        walk(root, treeUri.toString(), folderName, out, seen, 0)
    }

    private fun walk(
        dir: DocumentFile,
        folderId: String,
        folderName: String,
        out: MutableList<VideoItem>,
        seen: MutableSet<String>,
        depth: Int,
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
            out.add(
                VideoItem(
                    id = uri,
                    nativeId = null,
                    title = com.myplayer.cinema.util.titleOf(name),
                    filename = name,
                    folder = folderName,
                    folderId = folderId,
                    path = "",
                    uri = uri,
                    durationSec = 0.0,
                    size = child.length(),
                    modified = child.lastModified(),
                ),
            )
        }
    }

    // --------------------------------------------------------- thumbnails

    suspend fun thumbnail(item: VideoItem): ImageBitmap? = withContext(Dispatchers.IO) {
        thumbCache.get(item.id)?.let { return@withContext it }
        val bitmap: Bitmap? = try {
            resolver.loadThumbnail(Uri.parse(item.uri), Size(THUMB_WIDTH, THUMB_HEIGHT), null)
        } catch (_: Exception) {
            null
        }
        if (bitmap == null) {
            null
        } else {
            val image = bitmap.asImageBitmap()
            thumbCache.put(item.id, image)
            image
        }
    }

    fun cachedThumbnail(id: String): ImageBitmap? = thumbCache.get(id)

    // -------------------------------------------------------- share/delete

    fun shareVideos(activity: Activity, items: List<VideoItem>) {
        val uris = items.mapNotNull { runCatching { Uri.parse(it.uri) }.getOrNull() }
            .filter { it.scheme == "content" }
        if (uris.isEmpty()) throw IllegalStateException("These videos cannot be shared.")
        val first = uris.first()
        val mime = uris.mapNotNull { uri -> runCatching { resolver.getType(uri) }.getOrNull() }
            .firstOrNull { it.isNotBlank() } ?: "video/*"
        val share = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, first)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "video/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            }
        }
        val clip = ClipData.newUri(resolver, "videos", first)
        for (index in 1 until uris.size) clip.addItem(ClipData.Item(uris[index]))
        share.clipData = clip
        share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(share, "Share videos").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.startActivity(chooser)
    }

    fun mediaDeleteRequest(items: List<VideoItem>): android.content.IntentSender? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val mediaUris = items.mapNotNull { item ->
            val uri = runCatching { Uri.parse(item.uri) }.getOrNull()
            if (uri != null && uri.authority == MediaStore.AUTHORITY) uri else null
        }
        if (mediaUris.isEmpty()) return null
        return MediaStore.createDeleteRequest(resolver, mediaUris).intentSender
    }

    /** Deletes SAF documents (and MediaStore items on Android 10, which has no delete dialog). */
    suspend fun deleteItemsDirect(items: List<VideoItem>, onlyDocuments: Boolean = false): List<String> =
        withContext(Dispatchers.IO) {
            val deleted = ArrayList<String>()
            for (item in items) {
                val uri = runCatching { Uri.parse(item.uri) }.getOrNull() ?: continue
                val isMedia = uri.authority == MediaStore.AUTHORITY
                if (onlyDocuments && isMedia) continue
                val removed = try {
                    if (isMedia) {
                        resolver.delete(uri, null, null) > 0
                    } else {
                        DocumentFile.fromSingleUri(appContext, uri)?.delete() ?: false
                    }
                } catch (_: SecurityException) {
                    false
                } catch (_: Exception) {
                    false
                }
                if (removed) deleted.add(item.id)
            }
            deleted
        }

    // ------------------------------------------------------- local path

    /**
     * Resolves a real readable file path for a video. Needed by live captions
     * (MediaExtractor reads the container directly). MediaStore items usually
     * map straight to a path; SAF/cloud documents are copied to the cache once.
     */
    suspend fun resolveLocalFile(item: VideoItem): String? = withContext(Dispatchers.IO) {
        if (item.path.isNotBlank()) readablePath(File(item.path))?.let { return@withContext it }
        val uri = runCatching { Uri.parse(item.uri) }.getOrNull() ?: return@withContext null
        directPathFor(uri)?.let { return@withContext it }
        val target = cacheFileFor(item.id, item.uri)
        if (target.isFile && target.length() > 0L) return@withContext target.absolutePath
        val temp = File.createTempFile(target.name + ".", ".part", target.parentFile).apply { delete() }
        try {
            cleanupStaleParts()
            val input = resolver.openInputStream(uri) ?: return@withContext null
            input.use { source ->
                FileOutputStream(temp).use { sink -> source.copyTo(sink, 1 shl 16) }
            }
            if (temp.length() <= 0L) {
                temp.delete()
                return@withContext null
            }
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            target.absolutePath
        } catch (_: Exception) {
            temp.delete()
            null
        }
    }

    private fun readablePath(file: File): String? {
        if (!file.isFile || !file.canRead()) return null
        return runCatching {
            FileInputStream(file).use { it.read() }
            file.absolutePath
        }.getOrNull()
    }

    private fun directPathFor(uri: Uri): String? {
        val candidate = when (uri.scheme) {
            "file" -> uri.path
            "content" -> {
                val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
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
        return readablePath(File(candidate))
    }

    private fun cacheFileFor(id: String, uriString: String): File {
        val extension = uriString.substringAfterLast('.', "")
            .takeIf { it.length in 1..5 && it.all { ch -> ch.isLetterOrDigit() } } ?: "mp4"
        val digest = MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).take(8)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
        return File(streamCache, "v_$digest.$extension")
    }

    private fun cleanupStaleParts(maxAgeMs: Long = 60 * 60 * 1000L) {
        val cutoff = System.currentTimeMillis() - maxAgeMs
        runCatching {
            streamCache.listFiles()?.forEach { file ->
                if (file.isFile && file.name.endsWith(".part") && file.lastModified() < cutoff) file.delete()
            }
        }
    }

    companion object {
        private const val TREE_DEPTH = 8
        private const val THUMB_WIDTH = 480
        private const val THUMB_HEIGHT = 270
        private val VIDEO_EXTENSIONS = setOf(
            "mp4", "m4v", "mkv", "webm", "mov", "avi", "wmv", "flv", "ts", "m2ts",
            "mpg", "mpeg", "3gp", "ogv", "ogm", "divx", "vob", "f4v", "rmvb", "asf", "mts",
        )

        fun isVideoName(name: String): Boolean {
            val extension = name.substringAfterLast('.', "").lowercase()
            return extension.isNotEmpty() && extension in VIDEO_EXTENSIONS
        }

        fun displayNameOf(context: Context, uri: Uri): String? = runCatching {
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
    }
}