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

    /**
     * How loud a file is, up to 255, in steps of a hundredth of a second: [steps] of them,
     * beginning with step [from]. After its end it is silent. Takes over [fd].
     */
    external fun loudness(fd: Int, from: Long, steps: Int): ByteArray

    /**
     * Renders [project] into [fd], which it takes over, as a film of that size with [num] / [den]
     * frames a second. Returns false when cancelled.
     */
    external fun export(
        host: EngineHost,
        project: String,
        fd: Int,
        codec: String,
        mime: String,
        width: Int,
        height: Int,
        num: Int,
        den: Int,
        bitrate: Int,
        listener: ExportListener,
    ): Boolean
}

internal fun interface ExportListener {
    /** Called with the number of finished frames, out of [total]. Returns whether to go on. */
    fun onProgress(done: Long, total: Long): Boolean
}
