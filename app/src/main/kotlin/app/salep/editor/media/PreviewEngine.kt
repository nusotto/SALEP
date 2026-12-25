package app.salep.editor.media

import android.graphics.Bitmap
import android.net.Uri
import android.view.Surface
import app.salep.editor.core.Asset
import app.salep.editor.core.EditorSession

/** Shows and plays the open project. Positions are project frames. */
interface PreviewEngine {
    val frame: Long
    val playing: Boolean

    /** Takes over the current state of [session]; cheap enough to call after every edit. */
    fun setProject(session: EditorSession)

    /** Passing null returns only once the old surface is no longer in use. */
    fun setSurface(surface: Surface?, width: Int, height: Int)

    fun seek(frame: Long)
    fun play()
    fun pause()

    /** While resting, the engine leaves the decoders to the export. */
    fun rest(on: Boolean)
    fun release()
}

/** Files the user picked. */
interface MediaLibrary {
    /** Reads what [uri] holds and keeps access to it, or returns null when it cannot be used. */
    suspend fun open(uri: Uri): Asset?

    /** Whether every file added from now on makes the system forget an older one. */
    suspend fun isFull(): Boolean

    suspend fun isMissing(asset: Asset): Boolean

    /** What to call a file when talking about it. */
    suspend fun nameOf(uri: Uri): String

    /**
     * What a video shows at [us], or a picture at any time, standing upright and about [height]
     * pixels high. With [exact] it is that very frame, otherwise one close by that is quick to get.
     */
    suspend fun still(asset: Asset, us: Long, height: Int, exact: Boolean): Bitmap? = null

    /**
     * How loud a file is, up to 255, in steps of a hundredth of a second: [steps] of them,
     * beginning with step [from]. After its end it is silent.
     */
    suspend fun loudness(asset: Asset, from: Long, steps: Int): ByteArray? = null
}
