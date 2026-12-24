package app.salep.editor.ui

import android.net.Uri
import android.os.Looper
import android.view.Surface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import app.salep.editor.core.Asset
import app.salep.editor.core.ClipView
import app.salep.editor.core.Command
import app.salep.editor.core.EditorSession
import app.salep.editor.core.FrameRate
import app.salep.editor.core.Kind
import app.salep.editor.core.TextStyle
import app.salep.editor.core.TrackFlag
import app.salep.editor.media.MediaLibrary
import app.salep.editor.media.PreviewEngine
import app.salep.editor.ui.editor.EditorScreen
import app.salep.editor.ui.editor.EditorViewModel
import app.salep.editor.ui.theme.SalepTheme
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The real screen on the real Rust core; only decoding and files are stood in for. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "tr-w400dp-h860dp-xhdpi")
class EditorScreenTest {
    @get:Rule val compose = createComposeRule()

    private open class StillEngine : PreviewEngine {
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

    private class Shelf(private val gone: Set<String> = emptySet(), private val full: Boolean = false) : MediaLibrary {
        override suspend fun open(uri: Uri): Asset? =
            if (uri.scheme == "content") Asset(kind = Kind.Audio, uri = "$uri", name = "a", durationUs = 1_000_000) else null
        override suspend fun isFull() = full
        override suspend fun isMissing(asset: Asset) = asset.uri in gone
        override suspend fun nameOf(uri: Uri) = uri.toString()
    }

    private val rate = FrameRate(30, 1)
    private var engine: PreviewEngine = StillEngine()
    private val session = EditorSession.create("Deneme", 1920, 1080, rate)
    private lateinit var vm: EditorViewModel
    private var saved: String? = null

    private val view get() = session.state.value

    private fun at(frame: Long) = rate.frameToSample(frame)

    private fun media(kind: Kind, uri: String = "content://$kind") = session.apply(
        Command.AddAsset(Asset(kind = kind, uri = uri, name = "$kind.bin", durationUs = 2_000_000, width = 1920, height = 1080)),
    )!!

    private fun insert(asset: Int, frame: Long = 0, track: Int? = null) =
        session.apply(Command.InsertMedia(asset, track, at(frame)))!!

    private fun trackWith(kind: Kind): Int = insert(media(kind)).let { view.trackOf(it)!!.id }

    private fun show(library: MediaLibrary = Shelf()) {
        vm = EditorViewModel(session, engine, library, save = { saved = it })
        compose.setContent { SalepTheme { EditorScreen(vm, onBack = {}) } }
        compose.waitForIdle()
    }

    private fun clip(id: Int) = compose.onNodeWithTag("clip $id")

    private fun start(id: Int) = view.clip(id)!!.startSample

    /** Long-presses and drags by whole frames and rows, in the steps a finger would take. */
    private fun SemanticsNodeInteraction.dragBy(frames: Float, rows: Float = 0f) = performTouchInput {
        val dx = frames * 1600 / vm.timeline.samplesPerPx
        val dy = rows * TRACK_HEIGHT_DP * density
        down(Offset(width / 4f, centerY))
        advanceEventTime(viewConfiguration.longPressTimeoutMillis + 50)
        repeat(8) { moveBy(Offset(dx / 8, dy / 8)) }
        up()
    }

    private fun assertOnFrame(clip: ClipView) {
        assertEquals(0, clip.startSample % 1600)
        assertEquals(0, clip.endSample % 1600)
    }

    @Test
    fun `pausing leaves picture and playhead on the same frame`() {
        // The real engine runs on its own thread, and one more frame may pass before it hears of it.
        engine = object : StillEngine() {
            private var late = false
            override var frame = 0L
                get() = field.also { if (late) field++; late = false }
            override fun pause() {
                playing = false
                late = true
            }
            override fun seek(frame: Long) {
                late = false
                this.frame = frame
            }
        }
        insert(media(Kind.Video))
        show()
        vm.togglePlay()
        vm.togglePlay()
        assertEquals(vm.playhead, engine.frame)
    }

    @Test
    fun `the playhead arrives at the end together with the engine`() {
        // It may finish between two questions.
        engine = object : StillEngine() {
            override var playing = false
                get() {
                    if (field) frame = 60
                    field = false
                    return field
                }
        }
        insert(media(Kind.Video))
        show()
        vm.togglePlay()
        vm.follow()
        assertEquals(false, vm.playing)
        assertEquals(60L, vm.playhead)
    }

    @Test
    fun `dragging a clip lands on a frame`() {
        val id = insert(media(Kind.Video))
        show()
        clip(id).dragBy(frames = 10.4f)
        assertEquals(at(10), start(id))
        assertOnFrame(view.clip(id)!!)
    }

    @Test
    fun `dragging down moves a clip to the track below`() {
        val top = insert(media(Kind.Video))
        val below = session.apply(Command.AddTrack(Kind.Image))!!
        session.apply(Command.MoveTrack(below, 0))
        show()
        clip(top).dragBy(frames = 3f, rows = 1f)
        assertEquals(below, view.trackOf(top)!!.id)
        assertEquals(at(3), start(top))
    }

    @Test
    fun `an incompatible track sends the clip back`() {
        val id = insert(media(Kind.Video))
        val words = session.apply(Command.AddTrack(Kind.Text))!!
        session.apply(Command.MoveTrack(words, 0))
        show()
        clip(id).dragBy(frames = 5f, rows = 1f)
        assertNotEquals(words, view.trackOf(id)!!.id)
        assertEquals(0L, start(id))
    }

    @Test
    fun `clips on a locked track stay put`() {
        val id = insert(media(Kind.Video))
        session.apply(Command.SetTrack(view.trackOf(id)!!.id, TrackFlag.Locked, true))
        show()
        clip(id).dragBy(frames = 10f)
        assertEquals(0L, start(id))
    }

    @Test
    fun `handles trim to whole frames`() {
        val id = insert(media(Kind.Video))
        show()
        clip(id).performClick()
        compose.onNodeWithTag("trim start", useUnmergedTree = true).performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(7.3f * 1600 / vm.timeline.samplesPerPx / 10 + if (it == 0) viewConfiguration.touchSlop else 0f, 0f)) }
            up()
        }
        assertOnFrame(view.clip(id)!!)
        assertTrue("start is ${start(id) / 1600}", start(id) / 1600 in 6L..9L)
        assertEquals(at(60), view.clip(id)!!.endSample)
    }

    @Test
    fun `splitting at the playhead and undoing it`() {
        val id = insert(media(Kind.Video))
        show()
        clip(id).performClick()
        compose.runOnIdle { vm.seek(25) }
        compose.onNodeWithContentDescription("Böl").performClick()
        assertEquals(listOf(0L, at(25)), view.tracks.single().clips.map { it.startSample })
        compose.onNodeWithContentDescription("Geri al").performClick()
        assertEquals(1, view.tracks.single().clips.size)
    }

    @Test
    fun `splitting beside the clip says why nothing happened`() {
        val id = insert(media(Kind.Video))
        show()
        clip(id).performClick()
        compose.onNodeWithContentDescription("Böl").performClick()
        compose.onNodeWithText("Bölmek için oynatma çizgisini klibin içine getir.").assertIsDisplayed()
        assertEquals(1, view.tracks.single().clips.size)
    }

    @Test
    fun `scrubbing moves the playhead in whole frames`() {
        insert(media(Kind.Video))
        show()
        compose.onNodeWithTag("ruler").performTouchInput { swipeLeft(startX = centerX, endX = centerX - 200) }
        compose.waitForIdle()
        assertTrue(vm.playhead > 0)
        assertEquals(engine.frame, vm.playhead)
        assertEquals(at(vm.playhead), vm.timeline.originSample)
    }

    @Test
    fun `dragging a track by its handle changes the z-order`() {
        val video = trackWith(Kind.Video)
        val image = trackWith(Kind.Image)
        assertEquals(listOf(video, image), view.tracks.map { it.id })
        show()
        compose.onNodeWithTag("handle $image").performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(0f, TRACK_HEIGHT_DP * density * 1.2f / 10)) }
            up()
        }
        assertEquals(listOf(image, video), view.tracks.map { it.id })
    }

    @Test
    fun `track buttons hide, lock and mute`() {
        val video = trackWith(Kind.Video)
        val sound = trackWith(Kind.Audio)
        show()
        compose.onNodeWithTag("visible $video").assertIsOn().performClick().assertIsOff()
        compose.onNodeWithTag("locked $video").performClick()
        compose.onNodeWithTag("muted $sound").performClick()
        val byId = view.tracks.associateBy { it.id }
        assertTrue(!byId[video]!!.visible && byId[video]!!.locked && byId[sound]!!.muted)
    }

    @Test
    fun `turning quantize off frees sound but not pictures`() {
        val video = insert(media(Kind.Video))
        val sound = insert(media(Kind.Audio))
        show()
        clip(sound).dragBy(frames = 10.4f)
        assertEquals(at(10), start(sound))
        compose.onNodeWithTag("quantize").assertIsOn().performClick().assertIsOff()
        clip(sound).dragBy(frames = 4.4f)
        assertNotEquals(0L, start(sound) % 1600)
        clip(video).dragBy(frames = 10.4f)
        assertEquals(at(10), start(video))
    }

    @Test
    fun `a title is added and edited as one step`() {
        show()
        compose.onNodeWithContentDescription("Metin ekle").performClick()
        compose.onNodeWithTag("text field").performTextReplacement("Bölüm 1")
        val clip = view.tracks.single().clips.single()
        assertEquals("Bölüm 1", clip.style!!.text)
        compose.onNodeWithTag("longer frame").performScrollTo().performClick()
        assertEquals(at(91), view.clip(clip.id)!!.endSample)
        compose.runOnIdle { vm.undo() }
        assertTrue(view.tracks.isEmpty())
    }

    @Test
    fun `a clip whose file is gone says so`() {
        val id = insert(media(Kind.Video, uri = "content://gone"))
        show(Shelf(gone = setOf("content://gone")))
        clip(id).assertIsDisplayed()
        compose.onNodeWithText("Dosya bulunamadı", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `a new file that pushes out an old one says so`() {
        show(Shelf(full = true))
        compose.runOnIdle { vm.addMedia(listOf(Uri.parse("content://media/1"))) }
        compose.onNodeWithText("512", substring = true).assertIsDisplayed()
        assertEquals(1, view.tracks.single().clips.size)
    }

    @Test
    fun `edits are saved without being asked`() {
        show()
        assertNull(saved)
        compose.onNodeWithContentDescription("Metin ekle").performClick()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertTrue(saved!!.contains("\"tracks\":[{"))
    }

    private companion object {
        val TRACK_HEIGHT_DP = app.salep.editor.ui.editor.TrackHeight.value
    }
}
