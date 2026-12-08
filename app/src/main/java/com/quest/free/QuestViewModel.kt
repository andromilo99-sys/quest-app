package com.quest.free

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

enum class Screen { HOME, OPTIMIZE, ANTILAG, AUDIO }

sealed interface ExportState {
    data object Idle : ExportState
    data class Running(val progress: Float) : ExportState
    data class Done(val uri: Uri) : ExportState
    data class Failed(val message: String) : ExportState
}

class QuestViewModel(private val app: Application) : AndroidViewModel(app) {
    var screen by mutableStateOf(Screen.HOME)
    var videoUri by mutableStateOf<Uri?>(null)
    var audioUri by mutableStateOf<Uri?>(null)
    var muteOriginal by mutableStateOf(false)
    var state by mutableStateOf<ExportState>(ExportState.Idle)
    private var job: Job? = null

    fun open(s: Screen) {
        cancel()
        screen = s
        videoUri = null
        audioUri = null
        muteOriginal = false
        state = ExportState.Idle
    }

    fun back() = open(Screen.HOME)

    fun cancel() {
        job?.cancel()
        job = null
        if (state is ExportState.Running) state = ExportState.Idle
    }

    fun sizeOf(uri: Uri): Long =
        app.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        } ?: 0L

    fun start() {
        val video = videoUri ?: return
        if (sizeOf(video) > MAX_INPUT_BYTES) {
            state = ExportState.Failed("File is larger than 500 MB.")
            return
        }
        val mode = when (screen) {
            Screen.OPTIMIZE -> Mode.OPTIMIZE
            Screen.ANTILAG -> Mode.ANTILAG
            else -> Mode.AUDIO
        }
        state = ExportState.Running(0f)
        job = viewModelScope.launch {
            state = try {
                val uri = Exporter(app).run(mode, video, audioUri, muteOriginal, onProgress = { p ->
                    state = ExportState.Running(p)
                })
                ExportState.Done(uri)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                ExportState.Failed(e.message ?: "Export failed")
            }
        }
    }
}
