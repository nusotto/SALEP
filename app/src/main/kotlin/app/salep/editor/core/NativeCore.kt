package app.salep.editor.core

/** An edit the core refused. [code] names the reason, e.g. `locked`. */
class EditException(val code: String) : Exception(code)

/** A project file that cannot be opened: `tooNew`, or `damaged: …`. */
class ProjectLoadException(message: String) : Exception(message)

/**
 * The Rust core. Positions are samples. An id of -1 stands for "nothing", and a position of
 * [Long.MIN_VALUE] for "not possible".
 */
internal object NativeCore {
    init {
        Runtime.getRuntime().loadLibrary("salep_jni")
    }

    external fun create(name: String, width: Int, height: Int, num: Int, den: Int): Long
    external fun load(json: String): Long
    external fun destroy(handle: Long)
    external fun view(handle: Long): String
    external fun save(handle: Long): String
    external fun apply(handle: Long, command: String, merge: Boolean): Long
    external fun undo(handle: Long): Boolean
    external fun redo(handle: Long): Boolean
    external fun resolveMove(handle: Long, clip: Int, track: Int, at: Long): Long
    external fun resolveTrim(handle: Long, clip: Int, end: Boolean, at: Long): Long
    external fun frameToSample(num: Int, den: Int, frame: Long): Long
    external fun sampleToFrame(num: Int, den: Int, sample: Long): Long
    external fun dimensions(shortEdge: Int, aspectWidth: Int, aspectHeight: Int): Long
}
