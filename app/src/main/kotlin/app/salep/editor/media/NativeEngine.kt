package app.salep.editor.media

import android.content.Context
import android.view.Surface
import app.salep.editor.core.EditorSession

/** The preview engine in Rust. Used from the main thread only. */
class NativeEngine(context: Context) : PreviewEngine {
    /** Zero once released. The surface says goodbye only after the screen is gone, which may be later. */
    private var handle = NativeMedia.create(EngineHost(context))
    private val focus = AudioFocus(context.applicationContext, onLost = ::pause)

    private inline fun live(body: () -> Unit) {
        if (handle != 0L) body()
    }

    override val frame: Long get() = if (handle != 0L) NativeMedia.frame(handle) else 0

    override val playing: Boolean
        get() = (handle != 0L && NativeMedia.playing(handle)).also { if (!it) focus.leave() }

    override fun setProject(session: EditorSession) = live { NativeMedia.setProject(handle, session.handle) }

    override fun setSurface(surface: Surface?, width: Int, height: Int) =
        live { NativeMedia.setSurface(handle, surface, width, height) }

    override fun seek(frame: Long) = live { NativeMedia.seek(handle, frame) }

    override fun play() {
        live { if (focus.take()) NativeMedia.play(handle) }
    }

    override fun pause() {
        live { NativeMedia.pause(handle) }
        focus.leave()
    }

    override fun rest(on: Boolean) = live { NativeMedia.rest(handle, on) }

    override fun release() {
        focus.leave()
        live { NativeMedia.destroy(handle) }
        handle = 0
    }
}
