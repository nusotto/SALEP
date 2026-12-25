package app.salep.editor.media

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaCodecList
import android.media.MediaFormat
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.StringRes
import app.salep.editor.R
import app.salep.editor.core.FrameRate
import app.salep.editor.core.NativeCore
import app.salep.editor.core.ProjectView
import java.io.FileNotFoundException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface ExportState {
    data object Idle : ExportState
    data class Running(val done: Long, val total: Long) : ExportState
    data class Done(val video: Uri) : ExportState
    data class Failed(@param:StringRes val reason: Int) : ExportState
}

/** What kind of film to make. [quality] is in thousandths of the usual size of the file. */
data class FilmSettings(val width: Int, val height: Int, val rate: FrameRate, val quality: Int = USUAL) {
    /** The film as the project itself is. */
    constructor(project: ProjectView) : this(project.width, project.height, project.rate)

    val bitrate: Int get() = NativeCore.videoBitrate(width, height, rate.num, rate.den, quality)

    /** About how large the file gets for that many [samples]. */
    fun bytes(samples: Long): Long = NativeCore.filmBytes(bitrate, samples)

    companion object {
        const val USUAL = 1000
    }
}

/** One export at a time. It lives longer than the screen that asked for it, in [ExportService]. */
object Exporter {
    private class Job(val name: String, val json: String, val film: FilmSettings)

    private val current = MutableStateFlow<ExportState>(ExportState.Idle)
    val state: StateFlow<ExportState> = current.asStateFlow()

    private var job: Job? = null

    /** What to end with instead of a film, once the export is asked to stop. */
    @Volatile private var ending: ExportState? = null

    /** [json] is the saved form of [project], so later edits do not reach the film. */
    fun start(context: Context, project: ProjectView, json: String, film: FilmSettings = FilmSettings(project)) {
        if (current.value is ExportState.Running) return
        ending = null
        job = Job(project.name, json, film)
        current.value = ExportState.Running(0, project.durationFrames)
        try {
            context.startForegroundService(Intent(context, ExportService::class.java))
        } catch (e: IllegalStateException) {
            // Refused when the app left the screen at the last moment.
            refuse(e)
        }
    }

    /** The system does not let the export begin. */
    internal fun refuse(e: IllegalStateException) {
        Log.w("Salep", "Export did not start", e)
        job = null
        current.value = ExportState.Failed(R.string.export_stopped)
    }

    fun cancel() {
        ending = ExportState.Idle
    }

    /** The system does not let the export go on. */
    internal fun interrupt() {
        ending = ExportState.Failed(R.string.export_stopped)
    }

    /** The result has been seen. */
    fun dismiss() {
        if (current.value !is ExportState.Running) current.value = ExportState.Idle
    }

    /** Does the work on the calling thread. */
    internal fun run(context: Context, onProgress: (ExportState.Running) -> Unit) {
        val job = job.also { job = null } ?: return
        current.value = try {
            write(context, job, onProgress)
        } catch (_: FileNotFoundException) {
            ExportState.Failed(R.string.export_unreadable)
        } catch (e: Exception) {
            Log.w("Salep", "Export failed", e)
            ExportState.Failed(R.string.export_failed)
        }
    }

    private fun write(context: Context, job: Job, onProgress: (ExportState.Running) -> Unit): ExportState {
        val film = job.film
        val (codec, mime) = encoderFor(film.width, film.height)
            ?: return ExportState.Failed(R.string.export_too_big)
        val resolver = context.contentResolver
        val video = resolver.insert(
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName(job.name) + ".mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/SALEP")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            },
        ) ?: return ExportState.Failed(R.string.export_failed)
        var finished = false
        try {
            val fd = resolver.openFileDescriptor(video, "rw")!!.detachFd()
            finished = NativeMedia.export(
                EngineHost(context), job.json, fd, codec, mime,
                film.width, film.height, film.rate.num, film.rate.den, film.bitrate,
            ) { done, total ->
                val progress = ExportState.Running(done, total)
                current.value = progress
                onProgress(progress)
                ending == null
            }
            if (!finished) return ending ?: ExportState.Idle
            resolver.update(video, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            return ExportState.Done(video)
        } finally {
            // Half a film is of no use to anyone.
            if (!finished) resolver.delete(video, null, null)
        }
    }

    /** The system's choice for this size: H.264 plays everywhere, HEVC reaches further. */
    private fun encoderFor(width: Int, height: Int): Pair<String, String>? {
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        return listOf(MediaFormat.MIMETYPE_VIDEO_AVC, MediaFormat.MIMETYPE_VIDEO_HEVC).firstNotNullOfOrNull { mime ->
            codecs.findEncoderForFormat(MediaFormat.createVideoFormat(mime, width, height))?.let { it to mime }
        }
    }
}

/** A project name as a file name. */
internal fun fileName(project: String): String =
    project.map { if (it.isISOControl() || it in "/\\:*?\"<>|") '_' else it }.joinToString("")
        .trim(' ', '.').take(80).ifEmpty { "SALEP" }
