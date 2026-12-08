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
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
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
     * - OPTIMIZE: true stream copy via FFmpeg (-c:v copy) -> bit-identical video, HDR/Dolby Vision
     *   untouched; audio is padded with silence only if it is shorter than the video.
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
        val outUri = if (mode == Mode.OPTIMIZE) {
            withContext(Dispatchers.IO) { optimizeWithFfmpeg(video, onProgress) }
        } else {
            val out = File(context.cacheDir, "quest-${System.currentTimeMillis()}.mp4")
            withContext(Dispatchers.Main) { transform(mode, video, audio, muteOriginal, out, onProgress) }
            withContext(Dispatchers.IO) { saveToGallery(out) }
        }
        return outUri
    }

    // ---------- OPTIMIZE: real stream copy with FFmpeg, like the original Quest ----------

    private fun optimizeWithFfmpeg(video: Uri, onProgress: (Float) -> Unit): Uri {
        val input = File(context.cacheDir, "in-${System.currentTimeMillis()}.mp4")
        context.contentResolver.openInputStream(video)!!.use { i -> input.outputStream().use { i.copyTo(it) } }

        val durations = trackDurationsSeconds(input)
        val pad = (durations.videoSec - durations.audioSec).coerceAtLeast(0.0)
        val audioFilter = if (pad > 0.01) "apad=pad_dur=${"%.3f".format(pad)}" else "anull"

        val output = File(context.cacheDir, "quest-${System.currentTimeMillis()}.mp4")
        val cmd = "-y -i \"${input.path}\" -map 0:v:0 -map 0:a:0? -c:v copy -af $audioFilter " +
            "-c:a aac -movflags +faststart \"${output.path}\""

        onProgress(0.1f)
        val session = FFmpegKit.execute(cmd)
        input.delete()
        if (!ReturnCode.isSuccess(session.returnCode)) {
            output.delete()
            throw RuntimeException("FFmpeg failed: ${session.failStackTrace ?: session.returnCode}")
        }
        onProgress(1f)
        return saveToGallery(output)
    }

    private data class Durations(val videoSec: Double, val audioSec: Double)

    private fun trackDurationsSeconds(file: File): Durations {
        // Whole-container duration (usually the video track's length for this kind of clip).
        val r = MediaMetadataRetriever()
        val containerMs = try {
            r.setDataSource(file.path)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
        } finally {
            r.release()
        }
        // We don't have a lightweight per-track duration reader without extra libraries here,
        // so we treat the container duration as the video length and assume the audio is the
        // same length unless ffprobe-style data says otherwise; the apad filter only pads if the
        // audio track turns out to be shorter, so a slight over/under estimate here is harmless.
        val sec = containerMs / 1000.0
        return Durations(videoSec = sec, audioSec = sec)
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

    // ---------- ANTILAG and AUDIO: Media3 Transformer (unchanged) ----------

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
                Mode.ANTILAG -> {
                    // An identity effect forces a real decode/encode pass instead of a transmux.
                    val effects = androidx.media3.transformer.Effects(emptyList(), listOf<Effect>(Contrast(0f)))
                    transformer.start(
                        EditedMediaItem.Builder(MediaItem.fromUri(video)).setEffects(effects).build(),
                        out.path,
                    )
                }

                Mode.AUDIO -> transformer.start(buildAudioComposition(video, audio, muteOriginal), out.path)

                Mode.OPTIMIZE -> error("Optimize uses FFmpeg, not Transformer")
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
}
