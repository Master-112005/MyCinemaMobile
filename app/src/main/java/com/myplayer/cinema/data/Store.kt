package com.myplayer.cinema.data

import android.content.Context
import android.content.SharedPreferences
import com.myplayer.cinema.util.cleanVersion
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local persistence. Everything lives on the device; the only network call in
 * the app is the optional update check.
 */
class Store(context: Context) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences("mycinema", Context.MODE_PRIVATE)

    // The old Capacitor plugin stored chosen folders in its own preferences
    // file. Carry them over the first time the native app starts after an
    // in-place update so users do not have to pick their folders again.
    private val legacyPrefs: SharedPreferences =
        appContext.getSharedPreferences("mycinema_media", Context.MODE_PRIVATE)

    init {
        migrateLegacyFolders()
    }

    private fun migrateLegacyFolders() {
        if (prefs.contains(KEY_FOLDERS)) return
        val legacy = legacyPrefs.getStringSet("folders", null)
        if (legacy.isNullOrEmpty()) return
        prefs.edit().putString(KEY_FOLDERS, JSONArray(legacy.toList()).toString()).apply()
    }

    // ------------------------------------------------------------ settings

    fun loadSettings(): Settings {
        val raw = prefs.getString(KEY_SETTINGS, null) ?: return Settings()
        return runCatching {
            val obj = JSONObject(raw)
            val defaults = Settings()
            val sub = obj.optJSONObject("subtitleSettings")
            val cap = obj.optJSONObject("captionSettings")
            Settings(
                tapToToggle = obj.optBoolean("tapToToggle", defaults.tapToToggle),
                checkUpdates = obj.optBoolean("checkUpdates", defaults.checkUpdates),
                speed = obj.optDouble("speed", defaults.speed.toDouble()).toFloat().takeIf { it.isFinite() && it > 0f }
                    ?: defaults.speed,
                volume = obj.optInt("volume", defaults.volume).coerceIn(0, 150),
                volumeBoost = obj.optBoolean("volumeBoost", defaults.volumeBoost),
                fitMode = obj.optString("fitMode", defaults.fitMode).let { if (it == "cover") "cover" else "contain" },
                subtitleSettings = SubtitleSettings(
                    position = if (sub?.optString("position") == "top") "top" else "bottom",
                    size = sub?.optString("size")?.takeIf { s -> SUBTITLE_SIZES.any { it.first == s } } ?: "1",
                ),
                captionSettings = CaptionSettings(
                    mode = cap?.optString("mode")?.takeIf { m -> CAPTION_MODES.any { it.value == m } } ?: "off",
                    model = cap?.optString("model")?.takeIf { it.isNotBlank() } ?: "whisper-base",
                ),
            )
        }.getOrDefault(Settings())
    }

    fun saveSettings(settings: Settings) {
        val obj = JSONObject()
            .put("tapToToggle", settings.tapToToggle)
            .put("checkUpdates", settings.checkUpdates)
            .put("speed", settings.speed.toDouble())
            .put("volume", settings.volume)
            .put("volumeBoost", settings.volumeBoost)
            .put("fitMode", settings.fitMode)
            .put(
                "subtitleSettings",
                JSONObject()
                    .put("position", settings.subtitleSettings.position)
                    .put("size", settings.subtitleSettings.size),
            )
            .put(
                "captionSettings",
                JSONObject()
                    .put("mode", settings.captionSettings.mode)
                    .put("model", settings.captionSettings.model),
            )
        prefs.edit().putString(KEY_SETTINGS, obj.toString()).apply()
    }

    // ------------------------------------------------------------- folders

    fun loadFolderTrees(): List<String> {
        val raw = prefs.getString(KEY_FOLDERS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index -> array.optString(index).takeIf { it.isNotBlank() } }
        }.getOrDefault(emptyList())
    }

    fun saveFolderTrees(trees: List<String>) {
        prefs.edit().putString(KEY_FOLDERS, JSONArray(trees).toString()).apply()
    }

    // -------------------------------------------------------------- resume

    private val resumeLock = Any()
    private val resumeMap: MutableMap<String, ResumeEntry> = loadResume()

    private fun loadResume(): MutableMap<String, ResumeEntry> {
        val result = linkedMapOf<String, ResumeEntry>()
        val raw = prefs.getString(KEY_RESUME, null) ?: return result
        runCatching {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val entry = obj.optJSONObject(id) ?: continue
                val position = entry.optDouble("position", -1.0)
                val duration = entry.optDouble("duration", 0.0)
                if (position.isFinite() && position > 0 && duration.isFinite() && duration > 0) {
                    result[id] = ResumeEntry(position, duration, entry.optLong("updatedAt", 0L))
                }
            }
        }
        return result
    }

    private fun persistResumeLocked() {
        val obj = JSONObject()
        for ((id, entry) in resumeMap) {
            obj.put(
                id,
                JSONObject()
                    .put("position", entry.position)
                    .put("duration", entry.duration)
                    .put("updatedAt", entry.updatedAt),
            )
        }
        prefs.edit().putString(KEY_RESUME, obj.toString()).apply()
    }

    fun getResume(id: String): ResumeEntry? = synchronized(resumeLock) {
        val entry = resumeMap[id] ?: return null
        if (entry.position <= 0.0 || entry.position >= entry.duration) return null
        entry
    }

    fun getResumeMap(): Map<String, ResumeEntry> = synchronized(resumeLock) { resumeMap.toMap() }

    /** Matches the desktop/app rule: never remember the first or last 10 seconds. */
    fun saveResume(id: String, position: Double, duration: Double) {
        if (id.isBlank() || !position.isFinite() || !duration.isFinite() || duration <= 0.0) return
        if (position < RESUME_MIN || position > duration - RESUME_MIN) {
            clearResume(id)
            return
        }
        synchronized(resumeLock) {
            resumeMap[id] = ResumeEntry(position, duration, System.currentTimeMillis())
            if (resumeMap.size > RESUME_LIMIT) {
                resumeMap.entries
                    .sortedByDescending { it.value.updatedAt }
                    .drop(RESUME_LIMIT)
                    .forEach { resumeMap.remove(it.key) }
            }
            persistResumeLocked()
        }
    }

    fun clearResume(id: String) {
        synchronized(resumeLock) {
            if (resumeMap.remove(id) != null) persistResumeLocked()
        }
    }

    fun recentResume(limit: Int = CONTINUE_LIMIT): List<Pair<String, ResumeEntry>> = synchronized(resumeLock) {
        resumeMap.entries
            .filter { (_, entry) -> entry.position > RESUME_MIN && entry.position < entry.duration - RESUME_MIN }
            .sortedByDescending { (_, entry) -> entry.updatedAt }
            .take(limit)
            .map { it.key to it.value }
    }

    // ------------------------------------------------------------ durations

    fun loadDurations(): Map<String, Double> {
        val raw = prefs.getString(KEY_DURATIONS, null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val result = HashMap<String, Double>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val value = obj.optDouble(id, 0.0)
                if (value.isFinite() && value > 0.0) result[id] = value
            }
            result
        }.getOrDefault(emptyMap())
    }

    /** Duration learned while playing a SAF video; lets the library show its length. */
    fun saveDuration(id: String, seconds: Double) {
        if (id.isBlank() || !seconds.isFinite() || seconds <= 0.0) return
        val current = loadDurations().toMutableMap()
        val previous = current[id]
        if (previous != null && kotlin.math.abs(previous - seconds) < 0.5) return
        current[id] = seconds
        val obj = JSONObject()
        for ((key, value) in current) obj.put(key, value)
        prefs.edit().putString(KEY_DURATIONS, obj.toString()).apply()
    }
    // --------------------------------------------------------- update cache

    fun loadUpdateCache(): JSONObject? =
        prefs.getString(KEY_UPDATE, null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    fun saveUpdateCache(checkedAt: Long, release: UpdateRelease?, error: String?) {
        val obj = JSONObject()
            .put("checkedAt", checkedAt)
            .put("release", release?.toJson() ?: JSONObject.NULL)
            .put("error", error ?: JSONObject.NULL)
        prefs.edit().putString(KEY_UPDATE, obj.toString()).apply()
    }

    fun dismissedVersion(): String = cleanVersion(prefs.getString(KEY_DISMISSED, "") ?: "")

    fun dismissVersion(version: String) {
        prefs.edit().putString(KEY_DISMISSED, cleanVersion(version)).apply()
    }

    companion object {
        private const val KEY_SETTINGS = "mycinema.settings"
        private const val KEY_FOLDERS = "mycinema.folders"
        private const val KEY_RESUME = "mycinema.resume"
        private const val KEY_UPDATE = "mycinema.update"
        private const val KEY_DISMISSED = "mycinema.updateDismissed"
        private const val KEY_DURATIONS = "mycinema.durations"
        const val RESUME_MIN = 10.0
        const val CONTINUE_LIMIT = 12
        const val RESUME_LIMIT = 400
    }
}
