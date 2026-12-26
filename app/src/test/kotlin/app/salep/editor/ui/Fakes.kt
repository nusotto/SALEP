package app.salep.editor.ui

import android.net.Uri
import android.view.Surface
import app.salep.editor.core.Asset
import app.salep.editor.core.EditorSession
import app.salep.editor.core.Kind
import app.salep.editor.media.MediaLibrary
import app.salep.editor.media.PreviewEngine

/** Stands in for decoding: remembers where it was sent and shows nothing. */
internal open class StillEngine : PreviewEngine {
    override var frame = 0L
    override var playing = false
    override fun setProject(session: EditorSession) = Unit
    override fun setSurface(surface: Surface?, width: Int, height: Int) = Unit
    override fun seek(frame: Long) { this.frame = frame }
    override fun play() { playing = true }
    override fun pause() { playing = false }
    override fun rest(on: Boolean) = Unit
    override fun release() = Unit
}

/** Tells where it was asked to play, and is at the end of it at once. */
internal class Glimpse : StillEngine() {
    val played = mutableListOf<Long>()
    override fun play() { played += frame }
}

/** Stands in for the files on the device. */
internal class Shelf(
    private val gone: Set<String> = emptySet(),
    private val full: Boolean = false,
    private val kind: Kind = Kind.Audio,
) : MediaLibrary {
    override suspend fun open(uri: Uri): Asset? =
        if (uri.scheme == "content") Asset(kind = kind, uri = "$uri", name = "a", durationUs = 1_000_000) else null
    override suspend fun isFull() = full
    override suspend fun isMissing(asset: Asset) = asset.uri in gone
    override suspend fun nameOf(uri: Uri) = uri.toString()
}

/** A list that counts how often something is taken out of it, to tell whether the screen is drawn anew. */
internal class Watched<T>(private val list: List<T>) : AbstractList<T>() {
    var looks = 0
    override val size get() = list.size
    override fun get(index: Int) = list[index].also { looks++ }
}
