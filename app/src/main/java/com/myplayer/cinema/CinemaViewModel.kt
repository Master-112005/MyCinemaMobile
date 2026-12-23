package com.myplayer.cinema

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.myplayer.cinema.data.CaptionSettings
import com.myplayer.cinema.data.MediaRepository
import com.myplayer.cinema.data.PermissionDeniedException
import com.myplayer.cinema.data.ResumeEntry
import com.myplayer.cinema.data.Settings
import com.myplayer.cinema.data.Store
import com.myplayer.cinema.data.UpdateInstaller
import com.myplayer.cinema.data.UpdateRelease
import com.myplayer.cinema.data.UpdateRepository
import com.myplayer.cinema.data.UpdateResult
import com.myplayer.cinema.data.VideoItem
import com.myplayer.cinema.media.CaptionManager
import com.myplayer.cinema.util.isNewer
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

data class PlaybackSession(
    val item: VideoItem,
    val queue: List<VideoItem>,
)

data class UpdateUi(
    val result: UpdateResult? = null,
    val checking: Boolean = false,
    val sheetOpen: Boolean = false,
    val installing: Boolean = false,
    val progress: Int? = null,
    val note: String = "",
    val dismissed: String = "",
)

class CinemaViewModel(app: Application) : AndroidViewModel(app) {
    val store = Store(app)
    val repo = MediaRepository(app, store)
    val updates = UpdateRepository(app, store)
    val captions = CaptionManager(app)

    var settings by mutableStateOf(store.loadSettings())
        private set
    var folders by mutableStateOf(repo.listFolders())
        private set
    var videos by mutableStateOf<List<VideoItem>>(emptyList())
        private set
    var durations by mutableStateOf(store.loadDurations())
        private set
    var resumeMap by mutableStateOf<Map<String, ResumeEntry>>(store.getResumeMap())
        private set
    var loading by mutableStateOf(false)
        private set
    var loaded by mutableStateOf(false)
        private set
    var needsPermission by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    var statusKey by mutableIntStateOf(0)
        private set
    var session by mutableStateOf<PlaybackSession?>(null)
        private set
    var updateUi by mutableStateOf(UpdateUi())
        private set

    private var refreshJob: Job? = null

    init {
        refresh(showSpinner = false)
        if (settings.checkUpdates) checkUpdates(force = false, manual = false)
    }

    // ------------------------------------------------------------ library

    fun refresh(showSpinner: Boolean = true) {
        refreshJob?.cancel()
        loading = true
        refreshJob = viewModelScope.launch {
            try {
                folders = repo.listFolders()
                if (folders.isEmpty() && !repo.hasMediaAccess()) {
                    needsPermission = true
                    videos = emptyList()
                } else {
                    needsPermission = false
                    videos = repo.listVideos(folders)
                }
            } catch (_: PermissionDeniedException) {
                needsPermission = true
                videos = emptyList()
            } catch (_: Exception) {
                showStatus("Could not read the video library.")
            } finally {
                resumeMap = store.getResumeMap()
                durations = store.loadDurations()
                loading = false
                loaded = true
            }
        }
    }

    fun onPermissionResult(granted: Boolean) {
        if (granted) {
            needsPermission = false
            refresh()
        } else {
            showStatus("Video access is needed to build your library.")
        }
    }

    fun addFolder(uri: Uri) {
        viewModelScope.launch {
            runCatching { repo.addFolder(uri) }
                .onSuccess { list ->
                    folders = list
                    showStatus("Folder added.")
                    refresh(showSpinner = false)
                }
                .onFailure { showStatus("Could not add that folder.") }
        }
    }

    fun removeFolder(folderId: String) {
        folders = repo.removeFolder(folderId)
        showStatus("Folder removed.")
        refresh(showSpinner = false)
    }

    // ----------------------------------------------------------- settings

    fun updateSettings(transform: (Settings) -> Settings) {
        settings = transform(settings)
        store.saveSettings(settings)
    }

    fun updateCaptionSettings(transform: (CaptionSettings) -> CaptionSettings) {
        updateSettings { current -> current.copy(captionSettings = transform(current.captionSettings)) }
    }

    // ------------------------------------------------------------- player

    fun play(item: VideoItem, queue: List<VideoItem>) {
        val safeQueue = if (queue.any { it.id == item.id }) queue else listOf(item)
        session = PlaybackSession(item, safeQueue)
    }

    fun closePlayer() {
        session = null
        resumeMap = store.getResumeMap()
        durations = store.loadDurations()
    }

    fun recordDuration(item: VideoItem, seconds: Double) {
        store.saveDuration(item.id, seconds)
        durations = durations + (item.id to seconds)
    }

    fun notifyResumeChanged() {
        resumeMap = store.getResumeMap()
    }

    // ------------------------------------------------------------ delete

    fun deleteDirect(items: List<VideoItem>) {
        if (items.isEmpty()) return
        viewModelScope.launch {
            val deleted = repo.deleteItemsDirect(items)
            afterDelete(deleted)
        }
    }

    fun onSystemDeleteResult(mediaIds: List<String>, documents: List<VideoItem>, confirmed: Boolean) {
        viewModelScope.launch {
            if (!confirmed) {
                showStatus("Delete cancelled.")
                return@launch
            }
            val docDeleted = repo.deleteItemsDirect(documents, onlyDocuments = true)
            afterDelete(mediaIds + docDeleted)
        }
    }

    private fun afterDelete(deletedIds: List<String>) {
        for (id in deletedIds) store.clearResume(id)
        if (deletedIds.isEmpty()) {
            showStatus("Nothing was deleted.")
        } else {
            showStatus(if (deletedIds.size == 1) "Deleted 1 video." else "Deleted ${deletedIds.size} videos.")
        }
        refresh(showSpinner = false)
    }

    // ----------------------------------------------------------- updates

    fun visibleRelease(): UpdateRelease? {
        val result = updateUi.result ?: return null
        if (!result.available) return null
        val release = result.release ?: return null
        if (release.version == updateUi.dismissed) return null
        if (updates.isDismissed(release.version)) return null
        return release
    }

    fun checkUpdates(force: Boolean = false, manual: Boolean = false) {
        if (updateUi.checking) return
        updateUi = updateUi.copy(checking = true)
        viewModelScope.launch {
            val result = updates.checkForUpdates(force = force || manual)
            if (manual) {
                if (result.available && result.release != null) {
                    updateUi = updateUi.copy(
                        result = result,
                        checking = false,
                        sheetOpen = true,
                        note = "",
                        progress = null,
                    )
                } else {
                    updateUi = updateUi.copy(result = result, checking = false)
                    showStatus(result.error ?: "MyCinema is up to date.")
                }
            } else {
                updateUi = updateUi.copy(result = result, checking = false)
            }
        }
    }

    fun manualCheckUpdates() {
        if (updateUi.checking) return
        val cached = updates.cachedRelease()
        if (cached != null && isNewer(cached.version, updates.currentVersion) && !updates.isDismissed(cached.version)) {
            updateUi = updateUi.copy(
                result = UpdateResult(ok = true, release = cached, available = true, fromCache = true),
                sheetOpen = true,
                note = "",
                progress = null,
            )
            return
        }
        checkUpdates(force = true, manual = true)
    }

    fun openUpdateSheet() {
        val release = visibleRelease() ?: return
        if (updateUi.installing) return
        updateUi = updateUi.copy(sheetOpen = true, note = "", progress = null)
    }

    fun closeUpdateSheet() {
        if (updateUi.installing) return
        updateUi = updateUi.copy(sheetOpen = false, note = "", progress = null)
    }

    fun dismissUpdate() {
        val release = visibleRelease() ?: return
        updates.dismissRelease(release.version)
        updateUi = updateUi.copy(dismissed = release.version)
    }

    fun installUpdate() {
        if (updateUi.installing) return
        val release = updateUi.result?.release ?: return
        if (release.apkUrl.isBlank()) {
            if (release.page.isNotBlank()) {
                UpdateInstaller.openInBrowser(getApplication(), release.page)
                updateUi = updateUi.copy(note = "Opened the release page in your browser.")
            } else {
                updateUi = updateUi.copy(note = "This release has no APK attached.")
            }
            return
        }
        updateUi = updateUi.copy(installing = true, progress = 0, note = "")
        viewModelScope.launch {
            val outcome = UpdateInstaller.downloadAndInstall(getApplication(), release) { percent ->
                updateUi = updateUi.copy(progress = percent)
            }
            updateUi = updateUi.copy(
                installing = false,
                progress = null,
                note = outcome.error ?: "",
                sheetOpen = if (outcome.started) false else updateUi.sheetOpen,
            )
            if (!outcome.started && outcome.error != null) showStatus(outcome.error)
        }
    }

    // ------------------------------------------------------------- toast

    fun showStatus(message: String) {
        if (message.isBlank()) return
        status = message
        statusKey += 1
    }

    fun clearStatus(key: Int) {
        if (statusKey == key) status = ""
    }

    override fun onCleared() {
        super.onCleared()
        captions.shutdown()
    }
}
