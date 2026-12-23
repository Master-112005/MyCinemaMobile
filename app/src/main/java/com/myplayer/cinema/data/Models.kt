package com.myplayer.cinema.data

import org.json.JSONObject

/** One video discovered through MediaStore or a user-chosen SAF folder. */
data class VideoItem(
    val id: String,
    val nativeId: Long? = null,
    val title: String,
    val filename: String,
    val folder: String,
    val folderId: String = "",
    val path: String = "",
    val uri: String,
    val durationSec: Double = 0.0,
    val size: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val modified: Long = 0L,
) {
    val playUri: String get() = uri
}

/** A folder the user added through the system folder picker. */
data class FolderInfo(
    val id: String,
    val name: String,
    val path: String,
)

data class ResumeEntry(
    val position: Double,
    val duration: Double,
    val updatedAt: Long,
)

data class SubtitleSettings(
    val position: String = "bottom",
    val size: String = "1",
)

data class CaptionSettings(
    val mode: String = "off",
    val model: String = "whisper-base",
)

data class Settings(
    val tapToToggle: Boolean = false,
    val checkUpdates: Boolean = true,
    val speed: Float = 1f,
    val volume: Int = 100,
    val volumeBoost: Boolean = false,
    val fitMode: String = "contain",
    val subtitleSettings: SubtitleSettings = SubtitleSettings(),
    val captionSettings: CaptionSettings = CaptionSettings(),
)

data class UpdateRelease(
    val version: String,
    val tag: String = "v$version",
    val notes: String = "",
    val publishedAt: String = "",
    val page: String = "",
    val apkUrl: String = "",
    val apkName: String = "",
    val size: Long = 0L,
    val source: String = "github",
    val checkedAt: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("version", version)
        .put("tag", tag)
        .put("notes", notes)
        .put("publishedAt", publishedAt)
        .put("page", page)
        .put("apkUrl", apkUrl)
        .put("apkName", apkName)
        .put("size", size)
        .put("source", source)

    companion object {
        fun fromJson(obj: JSONObject?): UpdateRelease? {
            if (obj == null) return null
            val version = obj.optString("version").trim()
            if (version.isEmpty()) return null
            return UpdateRelease(
                version = version,
                tag = obj.optString("tag", "v$version"),
                notes = obj.optString("notes"),
                publishedAt = obj.optString("publishedAt"),
                page = obj.optString("page"),
                apkUrl = obj.optString("apkUrl"),
                apkName = obj.optString("apkName"),
                size = obj.optLong("size"),
                source = obj.optString("source", "github"),
            )
        }
    }
}

data class UpdateResult(
    val ok: Boolean,
    val release: UpdateRelease? = null,
    val available: Boolean = false,
    val error: String? = null,
    val fromCache: Boolean = false,
)

data class CaptionMode(
    val value: String,
    val label: String,
    val language: String,
    val task: String,
)

val CAPTION_MODES = listOf(
    CaptionMode("off", "Off", "", "transcribe"),
    CaptionMode("en", "English", "en", "transcribe"),
    CaptionMode("ja", "Japanese \u2192 English", "ja", "translate"),
    CaptionMode("ko", "Korean \u2192 English", "ko", "translate"),
    CaptionMode("auto", "Auto-detect \u2192 English", "", "translate"),
)

fun captionMode(value: String): CaptionMode = CAPTION_MODES.firstOrNull { it.value == value } ?: CAPTION_MODES[0]

val SUBTITLE_POSITIONS = listOf("bottom" to "Bottom", "top" to "Top")
val SUBTITLE_SIZES = listOf(
    "0.75" to "Small",
    "1" to "Medium",
    "1.25" to "Large",
    "1.5" to "Extra large",
)
