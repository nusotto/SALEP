package app.salep.editor.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** An open project. Holds no editing logic: commands go in, a fresh [ProjectView] comes out. */
class EditorSession private constructor(internal val handle: Long) : AutoCloseable {
    private val view = MutableStateFlow(read())
    val state: StateFlow<ProjectView> = view.asStateFlow()

    val rate: FrameRate get() = view.value.rate

    /**
     * Applies [command] and returns the id of what it made or changed. With [merge] it joins the
     * previous undo step.
     *
     * @throws EditException when the core refuses; the project is then unchanged.
     */
    fun apply(command: Command, merge: Boolean = false): Int? {
        val id = NativeCore.apply(handle, CoreJson.encodeToString(Command.serializer(), command), merge)
        refresh()
        return id.takeIf { it >= 0 }?.toInt()
    }

    fun undo() {
        if (NativeCore.undo(handle)) refresh()
    }

    fun redo() {
        if (NativeCore.redo(handle)) refresh()
    }

    /** Where the clip would start if it were dropped at sample [at], or null if it may not be. */
    fun resolveMove(clip: Int, track: Int, at: Long): Long? =
        NativeCore.resolveMove(handle, clip, track, at).takeIf { it != Long.MIN_VALUE }

    /** The same for a track of its own at [to] of the z-order. */
    fun resolveLift(clip: Int, to: Int, at: Long): Long? =
        NativeCore.resolveLift(handle, clip, to, at).takeIf { it != Long.MIN_VALUE }

    /**
     * Where that edge would end up if it were trimmed to sample [at]. On the main track a start
     * can lie before the start of the film, until the clips close up.
     */
    fun resolveTrim(clip: Int, end: Boolean, at: Long): Long? =
        NativeCore.resolveTrim(handle, clip, end, at).takeIf { it != Long.MIN_VALUE }

    /** Where the person put the clip for sample [at], or null for a sound. */
    fun placementAt(clip: Int, at: Long): Placement? =
        NativeCore.placementAt(handle, clip, at)?.let { CoreJson.decodeFromString(it) }

    /**
     * What the clip covers of the canvas there, whatever its motion makes of that. For a text it
     * takes how large it is on the canvas. Null for a sound.
     */
    fun outline(clip: Int, at: Long, textWidth: Int = 0, textHeight: Int = 0): CanvasBox? =
        NativeCore.outline(handle, clip, at, textWidth, textHeight)?.let { (left, top, width, height, turn) ->
            CanvasBox(left, top, width, height, turn)
        }

    fun save(): String = NativeCore.save(handle)

    override fun close() = NativeCore.destroy(handle)

    private fun refresh() {
        view.value = read().keeping(view.value)
    }

    private fun read(): ProjectView = CoreJson.decodeFromString(NativeCore.view(handle))

    companion object {
        fun create(name: String, width: Int, height: Int, rate: FrameRate) =
            EditorSession(NativeCore.create(name, width, height, rate.num, rate.den))

        /** @throws ProjectLoadException when the file is damaged or from a newer version. */
        fun load(json: String) = EditorSession(NativeCore.load(json))
    }
}
