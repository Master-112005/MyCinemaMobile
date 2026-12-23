package com.myplayer.cinema.data

import com.myplayer.cinema.util.folderLabel
import com.myplayer.cinema.util.folderPath
import com.myplayer.cinema.util.naturalCompare

/** One horizontal shelf: all videos that share a folder. */
data class FolderGroup(
    val folder: String,
    val title: String,
    val path: String,
    val items: List<VideoItem>,
)

data class FolderLabel(val name: String, val path: String)

/** Pure library logic; kept free of Android types so it can be unit tested. */
object LibraryLogic {
    fun filter(videos: List<VideoItem>, query: String): List<VideoItem> {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return videos
        return videos.filter { item ->
            item.title.lowercase().contains(needle) ||
                item.folder.lowercase().contains(needle) ||
                item.filename.lowercase().contains(needle)
        }
    }

    fun groupByFolder(videos: List<VideoItem>): List<FolderGroup> =
        videos.groupBy { it.folder }
            .map { (folder, items) ->
                val label = labelFor(folder)
                FolderGroup(
                    folder = folder,
                    title = label.name,
                    path = label.path,
                    items = items.sortedWith { a, b ->
                        val byTitle = naturalCompare(a.title, b.title)
                        if (byTitle != 0) byTitle else naturalCompare(a.filename, b.filename)
                    },
                )
            }
            .sortedWith { a, b ->
                val byTitle = naturalCompare(a.title, b.title)
                if (byTitle != 0) byTitle else a.folder.compareTo(b.folder, ignoreCase = true)
            }

    fun labelFor(folder: String): FolderLabel {
        val path = folderPath(folder)
        val name = folderLabel(folder)
        // The path is only worth showing when the folder name alone isn't the whole story.
        val showPath = path.isNotEmpty() && path != name
        return FolderLabel(name = name, path = if (showPath) path else "")
    }

    /**
     * Continue watching: saved positions that still exist in the current list,
     * newest first, capped at [limit].
     */
    fun continueWatching(
        videos: List<VideoItem>,
        resume: Map<String, ResumeEntry>,
        limit: Int = Store.CONTINUE_LIMIT,
    ): List<VideoItem> {
        val byId = videos.associateBy { it.id }
        return resume.entries
            .filter { (id, entry) ->
                byId.containsKey(id) &&
                    entry.position > Store.RESUME_MIN &&
                    entry.position < entry.duration - Store.RESUME_MIN
            }
            .sortedByDescending { (_, entry) -> entry.updatedAt }
            .take(limit)
            .mapNotNull { (id, _) -> byId[id] }
    }

    fun durationOf(item: VideoItem, durations: Map<String, Double>): Double =
        durations[item.id]?.takeIf { it > 0.0 } ?: item.durationSec
}
