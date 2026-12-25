package app.salep.editor

import app.salep.editor.core.EditorSession
import app.salep.editor.core.FrameRate

/** A project with a free timeline and nothing to undo. The magnet has tests of its own. */
internal fun freeSession(name: String, width: Int, height: Int, rate: FrameRate): EditorSession =
    EditorSession.create(name, width, height, rate).use { new ->
        EditorSession.load(new.save().replace(""""magnet":true,""", "")).also { check(!it.state.value.magnet) }
    }
