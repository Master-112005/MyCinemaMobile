package com.myplayer.cinema.media

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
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
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale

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
    ],
    requestCodes = [4107]
)
class MyCinemaMediaPlugin : Plugin() {

    companion object {
        private const val PREFS = "mycinema_media"
        private const val KEY_FOLDERS = "folders"
        private const val DELETE_REQUEST_CODE = 4107
        private const val TREE_DEPTH = 8
        private const val THUMB_WIDTH = 480
        private const val THUMB_HEIGHT = 270
        private const val THUMB_QUALITY = 78
        private const val AUDIO_BUFFER_SIZE = 1 shl 20

        // Containers store languages as ISO 639-2 ("eng", "hin"), which
        // `Locale.forLanguageTag` does not understand. Map the common ones to
        // their two-letter form so the sheet can show "English" not "eng".
        private val LANGUAGE_ALIASES = mapOf(
            "eng" to "en", "hin" to "hi", "jpn" to "ja", "chi" to "zh", "zho" to "zh",
            "spa" to "es", "fre" to "fr", "fra" to "fr", "ger" to "de", "deu" to "de",
            "kor" to "ko", "rus" to "ru", "ara" to "ar", "por" to "pt", "ita" to "it",
            "tam" to "ta", "tel" to "te", "mal" to "ml", "kan" to "kn", "ben" to "bn",
            "mar" to "mr", "guj" to "gu", "pan" to "pa", "pun" to "pa", "urd" to "ur",
            "tur" to "tr", "vie" to "vi", "tha" to "th", "ind" to "id", "may" to "ms",
            "msa" to "ms", "pol" to "pl", "dut" to "nl", "nld" to "nl", "swe" to "sv",
            "nor" to "no", "dan" to "da", "fin" to "fi", "gre" to "el", "ell" to "el",
            "heb" to "he", "per" to "fa", "fas" to "fa", "ukr" to "uk", "cze" to "cs",
            "ces" to "cs", "hun" to "hu", "rum" to "ro", "ron" to "ro", "fil" to "fil",
            "tgl" to "fil", "nep" to "ne", "sin" to "si", "swa" to "sw", "amh" to "am"
        )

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

    // A delete request on Android 11+ goes through a system confirmation
    // dialog, so its PluginCall and pending document URIs wait here until
    // handleOnActivityResult returns.
    private var pendingDeleteCall: PluginCall? = null
    private var pendingDeleteMedia: List<Uri> = emptyList()
    private var pendingDeleteDocs: List<Uri> = emptyList()

    private val captions by lazy {
        CaptionEngine(
            context,
            emit = { name, data -> notifyListeners(name, data) },
            log = { message, error -> android.util.Log.w("MyCinemaCaptions", message, error) }
        )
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
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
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
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: SecurityException) {
            // Read-only folders (or providers without persistable grants) still
            // work for playback; they just cannot be deleted through the app.
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
                // The folder still works for this session.
            }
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
            // Write to a uniquely named .part file and rename at the end: an
            // interrupted or concurrent copy must not look cache-complete.
            val temp = newPartFile(target)
            try {
                cleanupStaleParts()
                val uri = Uri.parse(uriString)
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("cannot open $uriString")
                input.use { source ->
                    FileOutputStream(temp).use { sink -> source.copyTo(sink, 1 shl 16) }
                }
                if (temp.length() <= 0L) throw IllegalStateException("copied an empty file")
                promoteCacheFile(temp, target)
                call.resolve(JSObject().put("path", target.absolutePath))
            } catch (error: Exception) {
                temp.delete()
                call.reject("could not open this video", error)
            }
        }
    }

    /** Seed with a unique sibling name so parallel jobs never share a `.part`. */
    private fun newPartFile(target: File): File {
        val temp = File.createTempFile(target.name + ".", ".part", target.parentFile)
        temp.delete()
        return temp
    }

    /**
     * Remove abandoned partial writes. Only old files are touched so a copy or
     * remux running on another worker thread is never deleted mid-write.
     */
    private fun cleanupStaleParts(maxAgeMs: Long = 60 * 60 * 1000L) {
        val cutoff = System.currentTimeMillis() - maxAgeMs
        runCatching {
            streamCache.listFiles()?.forEach { file ->
                if (file.isFile && file.name.endsWith(".part") && file.lastModified() < cutoff) {
                    file.delete()
                }
            }
        }
    }

    /** Atomically publish a finished `.part` file as the cache entry. */
    private fun promoteCacheFile(working: File, target: File) {
        synchronized(streamCache) {
            if (target.exists() && target.length() > 0L) {
                // Another worker finished the same cache entry first.
                working.delete()
                return
            }
            if (target.exists()) target.delete()
            if (working.renameTo(target)) return
            try {
                working.copyTo(target, overwrite = true)
            } catch (error: Exception) {
                target.delete()
                throw error
            } finally {
                working.delete()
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

    // ---------------------------------------------------------------- audio tracks

    /**
     * List the audio tracks inside one video.
     *
     * <video> in the WebView always plays the first track and exposes no
     * selection API, so the app builds its own picker from what the container
     * really holds: language, codec and channel layout per track.
     */
    @PluginMethod
    fun listAudioTracks(call: PluginCall) {
        background {
            val extractor = MediaExtractor()
            try {
                val file = resolveMediaFile(
                    call.getString("path"),
                    call.getString("uri"),
                    call.getString("id")
                ) ?: run {
                    call.reject("this video has not been prepared for playback yet")
                    return@background
                }
                extractor.setDataSource(file)

                val tracks = JSArray()
                var order = 0
                for (index in 0 until extractor.trackCount) {
                    val format = runCatching { extractor.getTrackFormat(index) }.getOrNull() ?: continue
                    val mime = runCatching { format.getString(MediaFormat.KEY_MIME) }.getOrNull() ?: continue
                    if (!mime.startsWith("audio/")) continue

                    // Metadata is provider-dependent: anything unexpected is
                    // treated as "no language" rather than failing the list.
                    val language = runCatching { format.getString(MediaFormat.KEY_LANGUAGE) }
                        .getOrNull() ?: ""
                    val channels = runCatching {
                        format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }.getOrDefault(0)
                    val sampleRate = runCatching {
                        format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }.getOrDefault(0)
                    val bitrate = runCatching {
                        format.getInteger(MediaFormat.KEY_BIT_RATE)
                    }.getOrDefault(0)

                    tracks.put(JSObject().apply {
                        put("index", index)
                        put("order", order)
                        put("mime", mime)
                        put("language", language)
                        put("channels", channels)
                        put("sampleRate", sampleRate)
                        put("bitrate", bitrate)
                        put("label", audioLabel(language, mime, channels, order))
                        // The first audio track is the one the WebView plays on
                        // its own, so the picker treats it as "original".
                        put("default", order == 0)
                        put("switchable", canSeparateAudio(mime))
                    })
                    order += 1
                }
                call.resolve(JSObject().put("tracks", tracks).put("count", order))
            } catch (error: Exception) {
                call.reject("could not read the audio tracks", error)
            } finally {
                runCatching { extractor.release() }
            }
        }
    }

    /**
     * Copy one audio track into a small cache file the WebView can play next to
     * the (muted) video. No transcoding: samples are remuxed as they are, which
     * is why only codecs MediaMuxer accepts are offered.
     */
    @PluginMethod
    fun prepareAudioTrack(call: PluginCall) {
        val trackIndex = call.getInt("trackIndex") ?: run {
            call.reject("trackIndex is required")
            return
        }
        // With `startSec` only a short window around the playhead is prepared,
        // which takes a moment, so the new audio can start right away while
        // the full track is prepared by a second call.
        val startSec = call.getDouble("startSec")?.takeIf { it.isFinite() && it >= 0.0 }
        val windowSec = (call.getDouble("windowSec") ?: 90.0).coerceIn(10.0, 600.0)

        background {
            try {
                val file = resolveMediaFile(
                    call.getString("path"),
                    call.getString("uri"),
                    call.getString("id")
                ) ?: run {
                    call.reject("this video has not been prepared for playback yet")
                    return@background
                }

                var mime = ""
                val probe = MediaExtractor()
                try {
                    probe.setDataSource(file)
                    if (trackIndex < 0 || trackIndex >= probe.trackCount) {
                        call.reject("no such audio track")
                        return@background
                    }
                    mime = runCatching {
                        probe.getTrackFormat(trackIndex).getString(MediaFormat.KEY_MIME)
                    }.getOrNull() ?: ""
                } finally {
                    runCatching { probe.release() }
                }

                val id = call.getString("id") ?: file
                val remuxFormat = when {
                    mime == "audio/mp4a-latm" -> MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
                    (mime == "audio/opus" || mime == "audio/vorbis") &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                        MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
                    else -> null
                }
                val canConvert = AudioTranscoder.hasDecoder(mime)
                if (remuxFormat == null && !canConvert) {
                    call.reject("this audio track cannot be separated on this device")
                    return@background
                }

                // A finished full track always wins, even for a window request.
                for (ext in arrayOf("m4a", "webm")) {
                    val cached = audioCacheFile(id, trackIndex, ext)
                    if (cached.isFile && cached.length() > 0L) {
                        call.resolve(
                            JSObject()
                                .put("path", cached.absolutePath)
                                .put("startSec", 0.0)
                                .put("partial", false)
                        )
                        return@background
                    }
                }
                cleanupStaleParts()

                val window = startSec != null
                val answer = { target: File, span: AudioTranscoder.Span? ->
                    val result = JSObject().put("path", target.absolutePath)
                    if (window && span != null) {
                        result.put("startSec", span.startSec)
                        result.put("endSec", span.endSec)
                        result.put("partial", true)
                        trimAudioWindows(id, trackIndex, target)
                    } else {
                        result.put("startSec", 0.0)
                        result.put("partial", false)
                    }
                    call.resolve(result)
                }

                // 1. Fast path: copy the samples untouched (AAC, Opus, Vorbis).
                var remuxError: Exception? = null
                if (remuxFormat != null) {
                    val ext = if (remuxFormat == MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM) "webm" else "m4a"
                    val target = if (window) audioWindowFile(id, trackIndex, ext) else audioCacheFile(id, trackIndex, ext)
                    try {
                        val span = remuxAudio(file, trackIndex, remuxFormat, target, startSec, windowSec)
                        answer(target, span)
                        return@background
                    } catch (error: Exception) {
                        remuxError = error
                    }
                }

                // 2. Decode and re-encode to AAC. Used for codecs MediaMuxer cannot
                //    store, and as a fallback when a plain copy fails on this device.
                if (canConvert) {
                    val target = if (window) audioWindowFile(id, trackIndex, "m4a") else audioCacheFile(id, trackIndex, "m4a")
                    val working = newPartFile(target)
                    try {
                        val span = if (window) {
                            AudioTranscoder.toAac(
                                file, trackIndex, working,
                                startSec = startSec ?: 0.0,
                                endSec = (startSec ?: 0.0) + windowSec,
                                rebase = true
                            )
                        } else {
                            AudioTranscoder.toAac(file, trackIndex, working)
                        }
                        if (working.length() <= 0L) throw IllegalStateException("empty output")
                        promoteCacheFile(working, target)
                        answer(target, span)
                    } catch (error: Exception) {
                        runCatching { working.delete() }
                        call.reject(describeAudioError("could not convert this audio track", error, remuxError))
                    }
                    return@background
                }

                call.reject(describeAudioError("could not extract this audio track", remuxError, null))
            } catch (error: Exception) {
                call.reject(describeAudioError("could not extract this audio track", error, null))
            }
        }
    }

    /**
     * Copy one track's samples into [target] without re-encoding. Throws on any
     * failure. With [startSec] only a window is copied and its timestamps are
     * moved to start at zero; the returned span says where it sits in the video.
     */
    private fun remuxAudio(
        file: String,
        trackIndex: Int,
        outputFormat: Int,
        target: File,
        startSec: Double?,
        windowSec: Double
    ): AudioTranscoder.Span? {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var started = false
        val working = newPartFile(target)
        var completed = false
        try {
            extractor.setDataSource(file)
            val format = extractor.getTrackFormat(trackIndex)
            val out = MediaMuxer(working.absolutePath, outputFormat)
            muxer = out
            extractor.selectTrack(trackIndex)
            val window = startSec != null
            val startUs = ((startSec ?: 0.0) * 1_000_000).toLong()
            val endUs = if (window) startUs + (windowSec * 1_000_000).toLong() else Long.MAX_VALUE
            if (window && startUs > 0L) {
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
            val outTrack = out.addTrack(format)
            out.start()
            started = true

            val declared = runCatching {
                format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
            }.getOrDefault(0)
            val capacity = maxOf(AUDIO_BUFFER_SIZE, minOf(declared, 4 * AUDIO_BUFFER_SIZE))
            val buffer = ByteBuffer.allocateDirect(capacity)
            val info = MediaCodec.BufferInfo()
            var lastUs = 0L
            var firstRawUs = -1L
            var lastRawUs = 0L
            while (true) {
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                val rawUs = extractor.sampleTime.coerceAtLeast(0L)
                if (rawUs > endUs) break
                if (firstRawUs < 0L) firstRawUs = rawUs
                lastRawUs = rawUs
                // Muxers reject timestamps that go backwards.
                val time = maxOf(if (window) rawUs - firstRawUs else rawUs, lastUs)
                lastUs = time
                info.set(
                    0,
                    size,
                    time,
                    if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                        MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else {
                        0
                    }
                )
                buffer.position(0)
                buffer.limit(size)
                out.writeSampleData(outTrack, buffer, info)
                if (!extractor.advance()) break
            }

            out.stop()
            started = false
            if (working.length() <= 0L || firstRawUs < 0L) throw IllegalStateException("empty output")
            promoteCacheFile(working, target)
            completed = true
            return if (window) {
                AudioTranscoder.Span(firstRawUs / 1_000_000.0, lastRawUs / 1_000_000.0)
            } else {
                null
            }
        } finally {
            runCatching { if (started) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
            if (!completed) runCatching { working.delete() }
        }
    }

    /** A short-lived file for one playhead window of a track. */
    private fun audioWindowFile(id: String, trackIndex: Int, extension: String): File =
        File(streamCache, "${audioWindowPrefix(id, trackIndex)}${System.nanoTime()}.$extension")

    private fun audioWindowPrefix(id: String, trackIndex: Int): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$id#$trackIndex".toByteArray())
            .take(8)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
        return "w_${digest}_"
    }

    /** Keep the newest few windows of this track (the one in use is [keep]). */
    private fun trimAudioWindows(id: String, trackIndex: Int, keep: File) {
        val prefix = audioWindowPrefix(id, trackIndex)
        runCatching {
            streamCache.listFiles()
                ?.filter { it.isFile && it.name.startsWith(prefix) && it != keep && !it.name.endsWith(".part") }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(2)
                ?.forEach { it.delete() }
        }
    }

    /** Native errors reach the user as a toast, so keep the real cause in it. */
    private fun describeAudioError(prefix: String, error: Exception?, earlier: Exception?): String {
        val detail = error?.let { "${it.javaClass.simpleName}: ${it.message ?: "no details"}" }
        val first = earlier?.let { " (copy failed: ${it.javaClass.simpleName}: ${it.message ?: "no details"})" } ?: ""
        return if (detail == null) prefix else "$prefix · $detail$first"
    }

    /**
     * The real file behind a prepared stream. Playback already resolved (or
     * copied) the item, so the cache copy from `prepareStream` is reused and
     * cloud documents are not downloaded twice.
     */
    private fun resolveMediaFile(path: String?, uriString: String?, id: String?): String? {
        if (!path.isNullOrBlank()) readablePath(File(path))?.let { return it }
        if (uriString.isNullOrBlank()) return null
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
        directPathFor(uri)?.let { return it }
        val cached = cacheFileFor(id ?: uriString, uriString)
        return if (cached.isFile && cached.length() > 0L) cached.absolutePath else null
    }

    /** Whether [mime] can be turned into a playable file: remuxed as is, or decoded and re-encoded to AAC. */
    private fun canSeparateAudio(mime: String): Boolean = when (mime) {
        "audio/mp4a-latm" -> true
        "audio/opus", "audio/vorbis" ->
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q || AudioTranscoder.hasDecoder(mime)
        // Anything else is decoded and re-encoded to AAC, which only needs a
        // decoder for it on this device.
        else -> AudioTranscoder.hasDecoder(mime)
    }

    private fun audioCacheFile(id: String, trackIndex: Int, extension: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$id#$trackIndex".toByteArray())
            .take(8)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
        return File(streamCache, "a_$digest.$extension")
    }

    private fun audioLabel(language: String, mime: String, channels: Int, order: Int): String {
        val parts = ArrayList<String>(3)
        languageName(language)?.let { parts.add(it) }
        codecName(mime)?.let { parts.add(it) }
        channelName(channels)?.let { parts.add(it) }
        if (parts.isEmpty()) parts.add("Track ${order + 1}")
        return parts.joinToString(" · ")
    }

    private fun languageName(language: String): String? {
        val code = language.trim().lowercase(Locale.ROOT)
        if (code.isEmpty() || code == "und" || code == "unknown" || code == "mul") return null
        val tag = LANGUAGE_ALIASES[code] ?: code
        val name = Locale.forLanguageTag(tag).displayName
        if (name.isBlank() || name.equals(tag, ignoreCase = true) || name.equals(code, ignoreCase = true)) {
            return code.uppercase(Locale.ROOT)
        }
        return name
    }

    private fun codecName(mime: String): String? = when (mime) {
        "audio/mp4a-latm" -> "AAC"
        "audio/ac3" -> "AC-3"
        "audio/eac3" -> "E-AC-3"
        "audio/dts" -> "DTS"
        "audio/opus" -> "Opus"
        "audio/vorbis" -> "Vorbis"
        "audio/flac" -> "FLAC"
        "audio/mpeg" -> "MP3"
        "audio/raw" -> "PCM"
        "audio/true-hd" -> "TrueHD"
        else -> mime.removePrefix("audio/").uppercase(Locale.ROOT).takeIf { it.isNotEmpty() }
    }

    private fun channelName(channels: Int): String? = when {
        channels <= 0 -> null
        channels == 1 -> "Mono"
        channels == 2 -> "Stereo"
        channels == 6 -> "5.1"
        channels == 8 -> "7.1"
        else -> "$channels ch"
    }

    // ---------------------------------------------------------------- share / delete

    /**
     * Hand one or more content URIs to Android's share sheet. The chooser gets
     * a temporary read grant through ClipData, so the receiving app can open
     * MediaStore items and SAF documents without any extra permission.
     */
    @PluginMethod
    fun shareVideos(call: PluginCall) {
        val raw = call.getArray("uris")?.toList<String>() ?: emptyList()
        val uris = raw.mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
        if (uris.isEmpty()) {
            call.reject("uris is required")
            return
        }

        val first = uris.first()
        val mime = uris
            .map { uri -> runCatching { context.contentResolver.getType(uri) }.getOrNull() }
            .firstOrNull { !it.isNullOrBlank() }
            ?: "video/*"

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
        val clip = ClipData.newUri(context.contentResolver, "videos", first)
        for (index in 1 until uris.size) clip.addItem(ClipData.Item(uris[index]))
        share.clipData = clip
        share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(share, "Share videos").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        Handler(Looper.getMainLooper()).post {
            try {
                val activity = getActivity()
                if (activity == null) {
                    call.reject("no activity")
                    return@post
                }
                activity.startActivity(chooser)
                call.resolve(JSObject().put("shared", uris.size))
            } catch (error: Exception) {
                call.reject("could not open the share sheet", error)
            }
        }
    }

    /**
     * Delete videos the user selected in the library.
     *
     * MediaStore items on Android 11+ go through `createDeleteRequest`, so the
     * system shows its own confirmation dialog; SAF documents are removed with
     * DocumentFile and only succeed when the folder grant includes write access.
     * Resolves with `{ cancelled, deleted: [uri, ...] }` so the web layer knows
     * exactly which cards to drop.
     */
    @PluginMethod
    fun deleteVideos(call: PluginCall) {
        val raw = call.getArray("uris")?.toList<String>() ?: emptyList()
        val uris = raw.mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
        if (uris.isEmpty()) {
            call.reject("uris is required")
            return
        }

        val mediaUris = uris.filter { it.authority == MediaStore.AUTHORITY }
        val documentUris = uris.filter { it.authority != MediaStore.AUTHORITY }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && mediaUris.isNotEmpty()) {
            if (pendingDeleteCall != null) {
                call.reject("a delete request is already open")
                return
            }
            val activity = getActivity()
            if (activity == null) {
                call.reject("no activity")
                return
            }
            pendingDeleteCall = call
            pendingDeleteMedia = mediaUris
            pendingDeleteDocs = documentUris
            try {
                val request = MediaStore.createDeleteRequest(context.contentResolver, mediaUris)
                activity.startIntentSenderForResult(
                    request.intentSender,
                    DELETE_REQUEST_CODE,
                    null,
                    0,
                    0,
                    0
                )
            } catch (error: Exception) {
                pendingDeleteCall = null
                pendingDeleteMedia = emptyList()
                pendingDeleteDocs = emptyList()
                call.reject("could not ask Android to delete these videos", error)
            }
            return
        }

        background {
            val deleted = deleteUris(uris)
            call.resolve(
                JSObject()
                    .put("cancelled", false)
                    .put("deleted", JSArray().apply { deleted.forEach { put(it.toString()) } })
            )
        }
    }

    override fun handleOnActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.handleOnActivityResult(requestCode, resultCode, data)
        if (requestCode != DELETE_REQUEST_CODE) return
        val call = pendingDeleteCall ?: return
        val mediaUris = pendingDeleteMedia
        val documentUris = pendingDeleteDocs
        pendingDeleteCall = null
        pendingDeleteMedia = emptyList()
        pendingDeleteDocs = emptyList()

        if (resultCode != Activity.RESULT_OK) {
            call.resolve(JSObject().put("cancelled", true).put("deleted", JSArray()))
            return
        }

        // The system dialog already removed the MediaStore URIs; remove any SAF
        // documents that were part of the same selection.
        background {
            val deleted = JSArray()
            for (uri in mediaUris) deleted.put(uri.toString())
            for (uri in deleteUris(documentUris)) deleted.put(uri.toString())
            call.resolve(JSObject().put("cancelled", false).put("deleted", deleted))
        }
    }

    private fun deleteUris(uris: List<Uri>): List<Uri> {
        val deleted = ArrayList<Uri>()
        for (uri in uris) {
            val removed = try {
                if (uri.authority == MediaStore.AUTHORITY) {
                    context.contentResolver.delete(uri, null, null) > 0
                } else {
                    DocumentFile.fromSingleUri(context, uri)?.delete() ?: false
                }
            } catch (_: SecurityException) {
                false
            } catch (_: Exception) {
                false
            }
            if (removed) deleted.add(uri)
        }
        return deleted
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

    // ---------------------------------------------------------- live captions

    @PluginMethod
    fun captionStatus(call: PluginCall) {
        call.resolve(captions.status())
    }

    @PluginMethod
    fun downloadCaptionModel(call: PluginCall) {
        val model = call.getString("model") ?: run {
            call.reject("model is required")
            return
        }
        captions.downloadModel(model) { error ->
            if (error == null) call.resolve(captions.status())
            else call.reject(error.message ?: "could not download the caption model")
        }
    }

    @PluginMethod
    fun cancelCaptionDownload(call: PluginCall) {
        captions.cancelDownload()
        call.resolve()
    }

    @PluginMethod
    fun deleteCaptionModel(call: PluginCall) {
        captions.deleteModel(call.getString("model") ?: "")
        call.resolve(captions.status())
    }

    /**
     * Starts (or restarts, after a seek) captioning. Resolves at once with the
     * session id; cues and state changes follow as events.
     */
    @PluginMethod
    fun startCaptions(call: PluginCall) {
        val path = resolveMediaFile(call.getString("path"), call.getString("uri"), call.getString("id"))
        if (path == null) {
            call.reject("this video has not been prepared for playback yet")
            return
        }
        val file = File(path)
        try {
            val session = captions.start(
                CaptionEngine.Params(
                    path = path,
                    videoKey = "${file.absolutePath}|${file.length()}|${file.lastModified()}",
                    modelId = call.getString("model") ?: "whisper-base",
                    language = call.getString("language") ?: "",
                    task = call.getString("task") ?: "transcribe",
                    from = call.getDouble("from") ?: 0.0,
                    trackHint = call.getInt("audioTrack"),
                    sendCached = call.getBoolean("sendCached") ?: true
                )
            )
            call.resolve(JSObject().put("session", session))
        } catch (error: IllegalArgumentException) {
            call.reject(error.message ?: "invalid caption options")
        }
    }

    @PluginMethod
    fun updateCaptionPlayhead(call: PluginCall) {
        captions.updatePlayhead(call.getDouble("position") ?: 0.0)
        call.resolve()
    }

    @PluginMethod
    fun stopCaptions(call: PluginCall) {
        captions.stop(call.getBoolean("release") ?: false)
        call.resolve()
    }

    private fun background(block: () -> Unit) {
        try {
            worker.execute(block)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // The plugin is being torn down; there is nobody left to answer.
        }
    }

    override fun handleOnDestroy() {
        captions.shutdown()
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
