package app.salep.editor.media

import android.view.Surface

/** The Rust media engine. */
internal object NativeMedia {
    init {
        Runtime.getRuntime().loadLibrary("salep_jni")
    }

    external fun create(host: EngineHost): Long
    external fun destroy(handle: Long)

    /** Copies the project out of the editor behind [session]. */
    external fun setProject(handle: Long, session: Long)

    /** Returns once the previous surface is no longer in use. */
    external fun setSurface(handle: Long, surface: Surface?, width: Int, height: Int)
    external fun seek(handle: Long, frame: Long)
    external fun play(handle: Long)
    external fun pause(handle: Long)
    external fun rest(handle: Long, on: Boolean)
    external fun frame(handle: Long): Long
    external fun playing(handle: Long): Boolean

    /** Describes a file as an asset without a name. Takes over [fd]. Throws when it is unusable. */
    external fun probe(fd: Int, picture: Boolean): String

    external fun videoBitrate(width: Int, height: Int, num: Int, den: Int): Int

    /** Renders [project] into [fd], which it takes over. Returns false when cancelled. */
    external fun export(
        host: EngineHost,
        project: String,
        fd: Int,
        codec: String,
        mime: String,
        bitrate: Int,
        listener: ExportListener,
    ): Boolean
}

internal fun interface ExportListener {
    /** Called with the number of finished frames. Returns whether to go on. */
    fun onProgress(frame: Long): Boolean
}
