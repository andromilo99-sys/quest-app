package com.quest.free

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Contrast
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class Mode { OPTIMIZE, ANTILAG, AUDIO }

/** Maximum input size, same as the original Quest (500 MB). Set to Long.MAX_VALUE to disable. */
const val MAX_INPUT_BYTES = 500L * 1024 * 1024

@OptIn(UnstableApi::class)
class Exporter(private val context: Context) {

    /**
     * Runs one export and returns the Uri of the finished video in the gallery (Movies/Quest).
     * - OPTIMIZE: no re-encode (transmux) -> HDR / Dolby Vision untouched, fast.
     * - ANTILAG: full re-encode to HEVC (HDR10 kept, Dolby Vision dropped) -> smoother playback, slower.
     * - AUDIO: mute original and/or add an audio track (cut to the video length).
     */
    suspend fun run(
        mode: Mode,
        video: Uri,
        audio: Uri?,
        muteOriginal: Boolean,
        onProgress: (Float) -> Unit,
    ): Uri {
        val out = File(context.cacheDir, "quest-${System.currentTimeMillis()}.mp4")
        withContext(Dispatchers.Main) { transform(mode, video, audio, muteOriginal, out, onProgress) }
        return withContext(Dispatchers.IO) { saveToGallery(out) }
    }

    private suspend fun transform(
        mode: Mode,
        video: Uri,
        audio: Uri?,
        muteOriginal: Boolean,
        out: File,
        onProgress: (Float) -> Unit,
    ) = suspendCancellableCoroutine<Unit> { cont ->
        val builder = Transformer.Builder(context).setHdrMode(Composition.HDR_MODE_KEEP_HDR)
        if (mode == Mode.ANTILAG) builder.setVideoMimeType(MimeTypes.VIDEO_H265)

        var poller: Job? = null
        val listener = object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                poller?.cancel()
                if (cont.isActive) cont.resume(Unit)
            }

            override fun onError(
                composition: Composition,
                exportResult: ExportResult,
                exportException: ExportException,
            ) {
                poller?.cancel()
                if (cont.isActive) cont.resumeWithException(exportException)
            }
        }
        val transformer = builder.addListener(listener).build()

        poller = CoroutineScope(Dispatchers.Main).launch {
            val holder = ProgressHolder()
            while (true) {
                if (transformer.getProgress(holder) != Transformer.PROGRESS_STATE_NOT_STARTED) {
                    onProgress(holder.progress / 100f)
                }
                delay(300)
            }
        }
        cont.invokeOnCancellation {
            poller?.cancel()
            transformer.cancel()
        }

        try {
            when (mode) {
                Mode.OPTIMIZE -> transformer.start(
                    EditedMediaItem.Builder(MediaItem.fromUri(video)).build(), out.path
                )

                Mode.ANTILAG -> {
                    // An identity effect forces a real decode/encode pass instead of a transmux.
                    val effects = Effects(emptyList(), listOf<Effect>(Contrast(0f)))
                    transformer.start(
                        EditedMediaItem.Builder(MediaItem.fromUri(video)).setEffects(effects).build(),
                        out.path,
                    )
                }

                Mode.AUDIO -> transformer.start(buildAudioComposition(video, audio, muteOriginal), out.path)
            }
        } catch (e: Exception) {
            poller?.cancel()
            if (cont.isActive) cont.resumeWithException(e)
        }
    }

    private fun buildAudioComposition(video: Uri, audio: Uri?, mute: Boolean): Composition {
        val videoItem = EditedMediaItem.Builder(MediaItem.fromUri(video))
            .setRemoveAudio(mute)
            .build()
        val sequences = mutableListOf(EditedMediaItemSequence.Builder(videoItem).build())

        if (audio != null) {
            val end = minOf(durationMs(audio), durationMs(video))
            val clip = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(0)
                .setEndPositionMs(end)
                .build()
            val audioItem = EditedMediaItem.Builder(
                MediaItem.Builder().setUri(audio).setClippingConfiguration(clip).build()
            ).setRemoveVideo(true).build()
            sequences += EditedMediaItemSequence.Builder(audioItem).build()
        }
        return Composition.Builder(sequences).build()
    }

    private fun durationMs(uri: Uri): Long {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(context, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: Long.MAX_VALUE
        } finally {
            r.release()
        }
    }

    private fun saveToGallery(file: File): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "Quest-${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Quest")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Cannot create gallery entry")
        resolver.openOutputStream(uri)!!.use { o -> file.inputStream().use { it.copyTo(o) } }
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        file.delete()
        return uri
    }
}
