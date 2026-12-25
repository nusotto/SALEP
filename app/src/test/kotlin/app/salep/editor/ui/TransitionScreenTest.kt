package app.salep.editor.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import app.salep.editor.core.Asset
import app.salep.editor.core.Command
import app.salep.editor.core.FrameRate
import app.salep.editor.core.Kind
import app.salep.editor.core.TrackFlag
import app.salep.editor.core.Transition
import app.salep.editor.core.TransitionKind
import app.salep.editor.freeSession
import app.salep.editor.ui.editor.EditorScreen
import app.salep.editor.ui.editor.EditorViewModel
import app.salep.editor.ui.theme.SalepTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Transitions as they are found, picked and changed on the screen. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "tr-w400dp-h860dp-xhdpi")
class TransitionScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** Tells where it was asked to play, and is at the end of it at once. */
    private class Glimpse : StillEngine() {
        val played = mutableListOf<Long>()
        override fun play() { played += frame }
    }

    private val rate = FrameRate(30, 1)
    private val engine = Glimpse()
    private val session = freeSession("Deneme", 1920, 1080, rate)
    private lateinit var vm: EditorViewModel

    private val view get() = session.state.value

    private fun at(frame: Long) = rate.frameToSample(frame)

    /** Two second clips that touch, on a track of their own. */
    private fun row(count: Int, kind: Kind = Kind.Video): List<Int> {
        val asset = session.apply(Command.AddAsset(Asset(kind = kind, uri = "content://a", name = "a", durationUs = 2_000_000)))!!
        val track = session.apply(Command.AddTrack(kind))!!
        return List(count) { session.apply(Command.InsertMedia(asset, track, at(it * 60L)))!! }
    }

    /** The timeline shows what is around [frame], which is near the first cut. */
    private fun show(frame: Long = 50) {
        vm = EditorViewModel(session, engine, Shelf()) {}
        vm.seek(frame)
        compose.setContent { SalepTheme { EditorScreen(vm, onBack = {}) } }
        compose.waitForIdle()
    }

    private fun played(clip: Int) = view.clip(clip)!!.cut?.transition

    private fun said(what: String) = compose.onNodeWithContentDescription(what)

    private fun gone(what: String) =
        compose.onAllNodes(hasContentDescription(what)).fetchSemanticsNodes().none { it.layoutInfo.isPlaced }

    @Test
    fun `the button on a cut opens the transitions`() {
        val clips = row(2)
        show()
        said("Geçiş ekle, 00:02:00").performClick()
        assertEquals(clips[1], vm.editedCut)
        compose.onNodeWithText("Yumuşak").assertIsDisplayed()
        said("Yok").assertIsSelected()
        assertEquals("the picture shows the cut", 60L, vm.playhead)
        compose.onNodeWithText("Bitti").performClick()
        compose.onNodeWithTag("ruler").assertIsDisplayed()
    }

    @Test
    fun `picking a transition plays it once`() {
        val (_, clip) = row(2)
        show()
        said("Geçiş ekle, 00:02:00").performClick()
        said("Sola itme").performScrollTo().performClick()
        val transition = played(clip)!!
        assertEquals(TransitionKind.PushLeft to 15L, transition.kind to transition.len)
        said("Sola itme").assertIsSelected()
        // It lasts from frame 53 to 68; half a second before is where it starts.
        assertEquals(listOf(38L), engine.played)
        // Once more, without another step to undo.
        said("Sola itme").performClick()
        assertEquals(listOf(38L, 38L), engine.played)
        said("Geri al").performClick()
        assertNull(played(clip))
        assertEquals("still open", clip, vm.editedCut)
    }

    @Test
    fun `things get a whole second to go`() {
        val (_, clip) = row(2)
        show()
        compose.runOnIdle { vm.editCut(clip) }
        compose.onNodeWithText("Üç boyutlu").performScrollTo().assertIsDisplayed()
        for (name in listOf("Takla", "Fırlatma", "Yaprak", "Topaç", "Çivi", "Sayfa çevirme", "Katlama", "Kırılma")) {
            said(name).performScrollTo().performClick().assertIsSelected()
            assertEquals(name, 30L, played(clip)!!.len)
        }
        said("Daire").performScrollTo().performClick()
        assertEquals("back to the usual length", 15L, played(clip)!!.len)
        compose.runOnIdle { vm.stretchTransition(20) }
        said("Takla").performScrollTo().performClick()
        assertEquals("a length that was chosen stays", 20L, played(clip)!!.len)
    }

    @Test
    fun `clips too short for the usual length do not make it a chosen one`() {
        val (short, clip) = row(2)
        session.apply(Command.TrimStart(short, at(50)))
        show()
        vm.editCut(clip)
        vm.setTransition(TransitionKind.Tumble)
        assertEquals(10L, played(clip)!!.len)
        vm.setTransition(TransitionKind.Circle)
        session.apply(Command.TrimStart(short, at(0)))
        assertEquals(15L, played(clip)!!.len)
    }

    @Test
    fun `playing stops shortly after the transition`() {
        val (_, clip) = row(2)
        session.apply(Command.SetTransition(clip, Transition(TransitionKind.Blur, 10)))
        val engine = StillEngine()
        vm = EditorViewModel(session, engine, Shelf()) {}
        vm.editCut(clip)
        vm.playTransition()
        assertEquals(40L, engine.frame)
        engine.frame = 79
        vm.follow()
        assertTrue(vm.playing)
        engine.frame = 81
        vm.follow()
        assertFalse(vm.playing || engine.playing)
        assertEquals(80L to 80L, vm.playhead to engine.frame)
        // Playing as usual does not stop there.
        vm.seek(70)
        vm.togglePlay()
        engine.frame = 100
        vm.follow()
        assertTrue(vm.playing)
    }

    @Test
    fun `a look cut short by the end of the film is over`() {
        val asset = session.apply(Command.AddAsset(Asset(kind = Kind.Image, uri = "content://a", name = "a", durationUs = 0)))!!
        fun put(frame: Long) = session.apply(Command.InsertMedia(asset, null, at(frame)))!!.also {
            session.apply(Command.TrimEnd(it, at(frame + 10)))
        }
        put(0)
        val clip = put(10)
        session.apply(Command.SetTransition(clip, Transition(TransitionKind.Blur, 10)))
        val engine = StillEngine()
        vm = EditorViewModel(session, engine, Shelf()) {}
        vm.editCut(clip)
        vm.playTransition()
        engine.pause()
        engine.frame = 20
        vm.follow()
        assertEquals(false to 20L, vm.playing to vm.playhead)
        vm.run(Command.TrimEnd(clip, at(90)))
        vm.togglePlay()
        engine.frame = 60
        vm.follow()
        assertTrue("goes on", vm.playing)
    }

    @Test
    fun `the panel opens where the transition in use is`() {
        val (_, clip) = row(2)
        session.apply(Command.SetTransition(clip, Transition(TransitionKind.Blink, 20)))
        show()
        compose.runOnIdle { vm.editCut(clip) }
        said("Göz kırpma").assertIsDisplayed()
    }

    @Test
    fun `none makes a plain cut again`() {
        val (_, clip) = row(2)
        session.apply(Command.SetTransition(clip, Transition(TransitionKind.Clock, 20)))
        show()
        said("Geçiş: Saat ibresi, 00:02:00").performClick()
        said("Saat ibresi").assertIsSelected()
        said("Yok").performScrollTo().performClick()
        assertNull(played(clip))
        said("Geçiş süresi").assertIsNotEnabled()
        assertTrue("there is nothing to play", engine.played.isEmpty())
    }

    @Test
    fun `the length changes in one step and stays between the clips`() {
        val (_, clip) = row(2)
        session.apply(Command.SetTransition(clip, Transition(TransitionKind.Circle, 15)))
        show()
        vm.editCut(clip)
        val slider = said("Geçiş süresi")
        slider.assertIsEnabled()
        for (len in listOf(20f, 33.4f, 999f)) slider.performSemanticsAction(SemanticsActions.SetProgress) { it(len) }
        assertEquals(60L, played(clip)!!.len)
        compose.onNodeWithText("2,00 s").assertIsDisplayed()
        assertEquals(TransitionKind.Circle, played(clip)!!.kind)
    }

    @Test
    fun `a finger pulls the length along`() {
        val (_, clip) = row(2)
        session.apply(Command.SetTransition(clip, Transition(TransitionKind.Circle, 15)))
        show()
        compose.runOnIdle { vm.editCut(clip) }
        said("Geçiş süresi").performTouchInput {
            down(Offset(width * 0.25f, centerY))
            repeat(10) { moveBy(Offset(width * 0.05f, 0f)) }
            up()
        }
        compose.waitForIdle()
        assertTrue("${played(clip)}", played(clip)!!.len in 40L..50L)
        assertEquals("shown once", 1, engine.played.size)
    }

    @Test
    fun `a gesture on the length is one step to undo`() {
        val (_, clip) = row(2)
        session.apply(Command.SetTransition(clip, Transition(TransitionKind.Circle, 15)))
        show()
        vm.editCut(clip)
        for (len in 16L..30L) vm.stretchTransition(len)
        vm.finishStretching()
        assertEquals(30L, played(clip)!!.len)
        assertEquals(listOf(30L), engine.played)
        vm.stretchTransition(31)
        vm.undo()
        assertEquals("a new gesture is a new step", 30L, played(clip)!!.len)
        vm.undo()
        assertEquals(15L, played(clip)!!.len)
    }

    @Test
    fun `one transition for every cut of the track`() {
        val clips = row(4)
        val others = row(2)
        show()
        compose.runOnIdle { vm.editCut(clips[2]) }
        said("Göz kırpma").performScrollTo().performClick()
        said("Bu kanaldaki bütün kesimlere uygula").performClick()
        assertEquals(List(3) { TransitionKind.Blink }, clips.drop(1).map { played(it)?.kind })
        assertNull(played(others[1]))
        compose.onNodeWithText("Bu kanaldaki 3 kesime uygulandı.").assertIsDisplayed()
        compose.runOnIdle { vm.undo() }
        assertEquals(listOf(null, TransitionKind.Blink, null), clips.drop(1).map { played(it)?.kind })
    }

    @Test
    fun `a single cut has no others to share with`() {
        val (_, clip) = row(2)
        show()
        compose.runOnIdle { vm.editCut(clip) }
        said("Bu kanaldaki bütün kesimlere uygula").assertIsNotEnabled()
    }

    @Test
    fun `a locked track says why its cuts stay as they are`() {
        val (_, clip) = row(2)
        session.apply(Command.SetTrack(view.trackOf(clip)!!.id, TrackFlag.Locked, true))
        show()
        said("Geçiş ekle, 00:02:00").performClick()
        compose.onNodeWithText("Bu kanal kilitli. Kliplerini düzenlemek için kilidini aç.").assertIsDisplayed()
        assertEquals(EditorViewModel.NONE, vm.editedCut)
    }

    @Test
    fun `only pictures that touch have a button`() {
        val (_, moved) = row(2)
        row(2, Kind.Audio)
        session.apply(Command.MoveClip(moved, view.trackOf(moved)!!.id, at(61)))
        show()
        assertTrue(gone("Geçiş ekle, 00:02:00") && gone("Geçiş ekle, 00:02:01"))
    }

    @Test
    fun `buttons make room when clips get narrow or are selected`() {
        val clips = row(3)
        show()
        compose.runOnIdle { vm.timeline.zoom(0.5f); vm.seek(90) }
        val (first, second) = "Geçiş ekle, 00:02:00" to "Geçiş ekle, 00:04:00"
        assertFalse(gone(first) || gone(second))
        // The handles of the first clip need the room on its edge.
        compose.runOnIdle { vm.select(clips[0]) }
        assertEquals(listOf(true, false), listOf(gone(first), gone(second)))
        compose.runOnIdle { vm.select(EditorViewModel.NONE) }
        assertFalse(gone(first))
        compose.runOnIdle { vm.timeline.zoom(0.1f) }
        assertEquals(listOf(true, true), listOf(gone(first), gone(second)))
    }

    @Test
    fun `the tool of a selected clip opens the nearer cut`() {
        val clips = row(3)
        show()
        compose.onNodeWithTag("clip ${clips[1]}").performClick()
        compose.runOnIdle { vm.seek(110) }
        said("Bu klibin kesimine geçiş koy").performScrollTo().performClick()
        assertEquals(clips[2], vm.editedCut)
        compose.runOnIdle { vm.closeCut(); vm.select(clips[1]); vm.seek(70) }
        said("Bu klibin kesimine geçiş koy").performScrollTo().performClick()
        assertEquals(clips[1], vm.editedCut)
    }

    @Test
    fun `a clip that touches nothing has no such tool`() {
        val clip = row(1).single()
        show()
        compose.onNodeWithTag("clip $clip").performClick()
        said("Klibi sil").assertExists()
        assertTrue(gone("Bu klibin kesimine geçiş koy"))
    }

    @Test
    fun `the panel closes with back and when its cut goes`() {
        val clip = row(1).single()
        show()
        compose.runOnIdle {
            vm.select(clip)
            vm.seek(20)
            vm.split()
            vm.editCut(vm.selected)
        }
        compose.onNodeWithText("Yumuşak").assertIsDisplayed()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(EditorViewModel.NONE, vm.editedCut)
        compose.runOnIdle { vm.editCut(view.tracks.single().clips[1].id) }
        said("Geri al").performClick()
        assertEquals(EditorViewModel.NONE, vm.editedCut)
        compose.onNodeWithTag("ruler").assertIsDisplayed()
    }
}
