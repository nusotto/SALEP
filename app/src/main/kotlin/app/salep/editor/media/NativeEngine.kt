package app.salep.editor.media

import android.content.Context
import android.view.Surface
import app.salep.editor.core.EditorSession

/** The preview engine in Rust. Used from the main thread only. */
class NativeEngine(context: Context) : PreviewEngine {
    private val handle = NativeMedia.create(EngineHost(context))
    private val focus = AudioFocus(context.applicationContext, onLost = ::pause)

    override val frame: Long get() = NativeMedia.frame(handle)

    override val playing: Boolean
        get() = NativeMedia.playing(handle).also { if (!it) focus.leave() }

    override fun setProject(session: EditorSession) = NativeMedia.setProject(handle, session.handle)

    override fun setSurface(surface: Surface?, width: Int, height: Int) =
        NativeMedia.setSurface(handle, surface, width, height)

    override fun seek(frame: Long) = NativeMedia.seek(handle, frame)

    override fun play() {
        if (focus.take()) NativeMedia.play(handle)
    }

    override fun pause() {
        NativeMedia.pause(handle)
        focus.leave()
    }

    override fun rest(on: Boolean) = NativeMedia.rest(handle, on)

    override fun release() {
        focus.leave()
        NativeMedia.destroy(handle)
    }
}
