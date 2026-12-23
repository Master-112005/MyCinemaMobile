package com.myplayer.cinema.media

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

data class CaptionDownload(val model: String, val received: Long, val total: Long)

/**
 * App-wide owner of the caption engine and model downloads. Both the library
 * settings sheet and the player sheet read [status] / [download] and call the
 * same methods, so a download keeps running while moving between screens.
 */
class CaptionManager(context: Context) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    val engine: CaptionEngine = CaptionEngine(appContext) { message, error ->
        Log.w("MyCinemaCaptions", message, error)
    }

    var status by mutableStateOf<CaptionStatus?>(null)
        private set

    var download by mutableStateOf<CaptionDownload?>(null)
        private set

    var lastError by mutableStateOf("")
        private set

    init {
        refreshStatus()
    }

    fun refreshStatus() {
        status = engine.status()
    }

    fun modelInfo(id: String): CaptionModelInfo? {
        status?.models?.firstOrNull { it.id == id }?.let { return it }
        val model = CaptionModels.find(id) ?: return null
        return CaptionModelInfo(
            id = model.id,
            label = model.label,
            note = model.note,
            approxMb = model.approxMb,
            installed = engine.isModelInstalled(id),
        )
    }

    fun modelInstalled(id: String): Boolean = modelInfo(id)?.installed == true

    fun downloadModel(id: String, onDone: (Boolean) -> Unit = {}) {
        if (download != null) return
        refreshStatus()
        if (modelInfo(id)?.installed == true) {
            onDone(true)
            return
        }
        lastError = ""
        download = CaptionDownload(id, 0L, 0L)
        engine.downloadModel(
            modelId = id,
            onProgress = { model, received, total ->
                mainHandler.post {
                    if (download?.model == model) download = CaptionDownload(model, received, total)
                }
            },
            onDone = { error ->
                mainHandler.post {
                    download = null
                    lastError = error?.message ?: ""
                    refreshStatus()
                    onDone(error == null)
                }
            },
        )
    }

    fun cancelDownload() {
        engine.cancelDownload()
    }

    fun deleteModel(id: String) {
        engine.deleteModel(id)
        refreshStatus()
    }

    fun shutdown() {
        engine.shutdown()
    }
}
