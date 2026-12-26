package app.salep.editor.ui

import android.graphics.RenderNode
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import app.salep.editor.core.Asset
import app.salep.editor.core.ClipView
import app.salep.editor.core.Command
import app.salep.editor.core.EditorSession
import app.salep.editor.core.FrameRate
import app.salep.editor.core.Kind
import app.salep.editor.freeSession
import app.salep.editor.media.MediaLibrary
import app.salep.editor.media.PreviewEngine
import app.salep.editor.ui.editor.EditorScreen
import app.salep.editor.ui.editor.EditorViewModel
import app.salep.editor.ui.theme.SalepTheme
import org.junit.Rule

/** The real screen on the real Rust core; only decoding and files are stood in for. */
abstract class EditorBench(
    protected val session: EditorSession = freeSession("Deneme", 1920, 1080, FrameRate(30, 1)),
) {
    @get:Rule val compose = createComposeRule()

    protected val rate = FrameRate(30, 1)
    protected var engine: PreviewEngine = StillEngine()
    protected lateinit var vm: EditorViewModel
    protected var saved: String? = null

    protected val view get() = session.state.value

    protected fun at(frame: Long) = rate.frameToSample(frame)

    protected fun media(kind: Kind, uri: String = "content://$kind", sound: Boolean = false) = session.apply(
        Command.AddAsset(
            Asset(
                kind = kind, uri = uri, name = "$kind.bin", durationUs = 2_000_000, width = 1920, height = 1080,
                hasAudio = sound,
            ),
        ),
    )!!

    protected fun insert(asset: Int, frame: Long = 0, track: Int? = null) =
        session.apply(Command.InsertMedia(asset, track, at(frame)))!!

    protected fun show(library: MediaLibrary = Shelf(), save: (String) -> Unit = { saved = it }) {
        vm = EditorViewModel(session, engine, library, save)
        compose.setContent { SalepTheme { EditorScreen(vm, onBack = {}) } }
        compose.waitForIdle()
    }

    /** Draws the screen as a phone does: only what has changed since the last time is drawn anew. */
    protected fun draw() = compose.runOnIdle {
        val screen = (compose.onRoot().fetchSemanticsNode().root as ViewRootForTest).view
        val node = RenderNode("screen").apply { setPosition(0, 0, screen.width, screen.height) }
        screen.draw(node.beginRecording())
        node.endRecording()
    }

    protected fun clip(id: Int) = compose.onNodeWithTag("clip $id")

    protected fun now(id: Int): ClipView = view.clip(id)!!

    /** Presses something in the strip below the timeline. */
    protected fun press(name: String) {
        compose.onNodeWithContentDescription(name).performScrollTo().performClick()
        compose.waitForIdle()
    }

    protected fun undo() = compose.runOnIdle { vm.undo() }

    /** One of several choices in a panel. */
    protected fun choice(text: String) = compose.onNode(hasText(text) and isSelectable())

    /** Puts a slider somewhere and lets go of it. */
    protected fun SemanticsNodeInteraction.slideTo(value: Float) {
        performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
        compose.waitForIdle()
    }

    protected fun slider(name: String) = compose.onNodeWithContentDescription(name)
}
