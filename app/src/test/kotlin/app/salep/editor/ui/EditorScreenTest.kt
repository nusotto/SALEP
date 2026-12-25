package app.salep.editor.ui

import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toAndroidRect
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.roundToIntRect
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import app.salep.editor.core.Asset
import app.salep.editor.core.ClipView
import app.salep.editor.core.Command
import app.salep.editor.core.Kind
import app.salep.editor.core.TextStyle
import app.salep.editor.core.TrackFlag
import app.salep.editor.ui.editor.EditorViewModel
import app.salep.editor.ui.editor.Panel
import java.io.IOException
import java.time.Duration
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "tr-w400dp-h860dp-xhdpi")
class EditorScreenTest : EditorBench() {
    private fun trackWith(kind: Kind): Int = insert(media(kind)).let { view.trackOf(it)!!.id }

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

    /** Taps the picture of [frame], [part] of the way into it, on something as wide as the lanes. */
    private fun SemanticsNodeInteraction.tapFrame(frame: Long, part: Float = 0.5f) = performTouchInput {
        click(Offset(vm.timeline.x(at(frame)) + part * 1600 / vm.timeline.samplesPerPx, centerY))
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
        compose.onNodeWithText("Önce oynatma çizgisini klibin içine getir.").assertIsDisplayed()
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
    fun `the timeline stays where the finger leaves it`() {
        insert(media(Kind.Video))
        show()
        val ruler = compose.onNodeWithTag("ruler")
        ruler.performTouchInput {
            down(center)
            repeat(8) { moveBy(Offset(-20f, 0f), delayMillis = 8) }
        }
        val frame = compose.runOnIdle { vm.playhead }
        assertTrue("frame $frame", frame in 10L..30L)
        ruler.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(frame, vm.playhead)
    }

    @Test
    fun `tapping the ruler goes there and keeps the selection`() {
        val id = insert(media(Kind.Video))
        show()
        clip(id).performClick()
        assertEquals("the first tap only selects", 0L, vm.playhead)
        compose.onNodeWithTag("ruler").tapFrame(17)
        assertEquals(17L, vm.playhead)
        assertEquals(17L, engine.frame)
        assertEquals(id, vm.selected)
        // The usual way to cut: select, point, split.
        compose.onNodeWithContentDescription("Böl").performClick()
        assertEquals(listOf(0L, at(17)), view.tracks.single().clips.map { it.startSample })
    }

    @Test
    fun `tapping past either end goes to that end`() {
        insert(media(Kind.Video))
        show()
        compose.runOnIdle { vm.seek(50) }
        compose.onNodeWithTag("ruler").tapFrame(80)
        assertEquals(60L, vm.playhead)
        compose.runOnIdle { vm.seek(10) }
        compose.onNodeWithTag("ruler").tapFrame(-20)
        assertEquals(0L, vm.playhead)
    }

    @Test
    fun `pinching zooms and is no tap`() {
        val id = insert(media(Kind.Video))
        show()
        clip(id).performClick()
        compose.runOnIdle { vm.seek(30) }
        val before = vm.timeline.samplesPerPx
        for (tag in listOf("ruler", "clip $id", "lanes")) {
            compose.onNodeWithTag(tag).performTouchInput {
                val y = if (tag == "lanes") bottom - 10f else centerY
                pinch(Offset(80f, y), Offset(40f, y), Offset(160f, y), Offset(200f, y))
            }
            assertEquals(tag, 30L, vm.playhead)
            assertEquals(tag, id, vm.selected)
        }
        assertTrue(vm.timeline.samplesPerPx < before)
    }

    @Test
    fun `tapping an empty stretch of a track goes there and clears the selection`() {
        val id = insert(media(Kind.Video))
        insert(media(Kind.Image), frame = 70)
        show()
        clip(id).performClick()
        compose.runOnIdle { vm.seek(60) }
        compose.onNodeWithTag("lanes").tapFrame(65)
        assertEquals(65L, vm.playhead)
        assertEquals(EditorViewModel.NONE, vm.selected)
    }

    @Test
    fun `tapping a selected clip again goes to that place in it`() {
        val id = insert(media(Kind.Video))
        show()
        // Close up, so that the clip starts far outside the screen.
        compose.runOnIdle { repeat(2) { vm.timeline.zoom(2f) }; vm.seek(50) }
        val tap: () -> Unit = {
            clip(id).performTouchInput {
                // Counted from the part of the clip that can be seen, which starts with the lanes.
                click(Offset(vm.timeline.x(at(47)) + 8f, centerY))
            }
        }
        tap()
        assertEquals(id, vm.selected)
        assertEquals(50L, vm.playhead)
        tap()
        assertEquals(id, vm.selected)
        assertEquals(47L, vm.playhead)
    }

    @Test
    fun `up close the frame under the finger is the one that counts`() {
        insert(media(Kind.Video))
        show()
        compose.runOnIdle { vm.timeline.zoom(16f); vm.seek(20) }
        for (part in listOf(0.1f, 0.5f, 0.9f)) {
            compose.onNodeWithTag("ruler").tapFrame(21, part)
            assertEquals("at $part of the frame", 21L, vm.playhead)
            compose.runOnIdle { vm.seek(20) }
        }
    }

    @Test
    fun `after a tap the timeline glides to its place`() {
        insert(media(Kind.Video))
        show()
        val middle = vm.timeline.x(0)
        val finger = vm.timeline.x(at(20))
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("ruler").tapFrame(20)
        // The picture is there at once, and what the finger points at does not jump away.
        assertEquals(20L, engine.frame)
        assertEquals(finger, vm.timeline.x(at(20)))
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(100)
        assertTrue("on its way", vm.timeline.x(at(20)) in middle + 1 until finger)
        compose.mainClock.advanceTimeBy(300)
        assertEquals(middle, vm.timeline.x(at(20)))
    }

    /** Drags the timeline by whole frames and tells where the playhead was after each. */
    private fun scrub(frames: Int): List<Long> {
        val ruler = compose.onNodeWithTag("ruler")
        val step = -1600f / vm.timeline.samplesPerPx * if (frames < 0) -1 else 1
        ruler.performTouchInput {
            down(center)
            moveBy(Offset(if (frames < 0) viewConfiguration.touchSlop else -viewConfiguration.touchSlop, 0f))
        }
        val seen = List(kotlin.math.abs(frames)) {
            ruler.performTouchInput { moveBy(Offset(step, 0f)) }
            compose.runOnIdle { vm.playhead }
        }
        ruler.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(seen.last(), vm.playhead)
        return seen
    }

    @Test
    fun `the playhead holds on to a cut nearby and lets go of it again`() {
        val id = insert(media(Kind.Video))
        session.apply(Command.Split(id, at(25)))
        show()
        for ((from, frames) in listOf(15L to 20, 35L to -20)) {
            compose.runOnIdle { vm.seek(from) }
            val seen = scrub(frames)
            assertTrue("$seen", seen.count { it == 25L } >= 3 && 24L !in seen && 26L !in seen)
            assertEquals(from + frames, seen.last())
        }
    }

    @Test
    fun `a new grip starts from the cut that is held`() {
        val id = insert(media(Kind.Video))
        session.apply(Command.Split(id, at(25)))
        show()
        compose.runOnIdle { vm.seek(20) }
        assertEquals(25L, scrub(6).last())
        assertEquals(25L, scrub(1).last())
    }

    @Test
    fun `up close no frame is skipped beside a cut`() {
        val id = insert(media(Kind.Video))
        session.apply(Command.Split(id, at(25)))
        show()
        compose.runOnIdle { vm.timeline.zoom(4f); vm.seek(22) }
        assertEquals((23L..28L).toList(), scrub(6))
    }

    @Test
    fun `tapping beside a cut lands on it`() {
        val id = insert(media(Kind.Video))
        session.apply(Command.Split(id, at(25)))
        show()
        compose.onNodeWithTag("ruler").tapFrame(26)
        assertEquals(25L, vm.playhead)
        compose.onNodeWithTag("ruler").tapFrame(29)
        assertEquals(29L, vm.playhead)
    }

    /** A film of an hour and a half, most of which is far off the screen. */
    private fun longFilm(): Int = insert(media(Kind.Image)).also { session.apply(Command.TrimEnd(it, at(162_000))) }

    @Test
    fun `the overview reaches every part of a long film at once`() {
        val id = longFilm()
        show()
        clip(id).performClick()
        val overview = compose.onNodeWithTag("overview")
        overview.performTouchInput { click(center) }
        assertEquals(81_000.0, vm.playhead.toDouble(), 200.0)
        assertEquals(engine.frame, vm.playhead)
        overview.performTouchInput { click(centerRight - Offset(2f, 0f)) }
        assertEquals(162_000L, vm.playhead)
        overview.performTouchInput { click(centerLeft + Offset(2f, 0f)) }
        assertEquals(0L, vm.playhead)
        assertEquals("the clip stays selected", id, vm.selected)
    }

    @Test
    fun `the overview follows the finger and stays where it leaves`() {
        longFilm()
        show()
        val overview = compose.onNodeWithTag("overview")
        overview.performTouchInput { down(centerLeft) }
        val seen = List(5) {
            overview.performTouchInput { moveBy(Offset(width / 10f, 0f), delayMillis = 8) }
            compose.runOnIdle { vm.playhead }
        }
        assertEquals(seen.sorted().distinct(), seen)
        overview.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(seen.last(), vm.playhead)
        assertEquals(81_000.0, vm.playhead.toDouble(), 200.0)
    }

    @Test
    fun `a screen reader can use the overview as a slider`() {
        insert(media(Kind.Video))
        show()
        compose.onNodeWithTag("overview").performSemanticsAction(SemanticsActions.SetProgress) { it(42f) }
        assertEquals(42L, vm.playhead)
        compose.onNodeWithTag("overview").assert(hasStateDescription("00:01:12"))
    }

    @Test
    fun `dragging the overview from its edge is not a swipe back`() {
        longFilm()
        show()
        compose.waitForIdle()
        val overview = compose.onNodeWithTag("overview").fetchSemanticsNode()
        val free = (overview.root as ViewRootForTest).view.systemGestureExclusionRects
        assertEquals(listOf(overview.boundsInRoot.roundToIntRect().toAndroidRect()), free)
    }

    @Test
    fun `an empty project has no overview`() {
        show()
        compose.onNodeWithTag("overview").assertDoesNotExist()
        insert(media(Kind.Video))
        compose.onNodeWithTag("overview").assertIsDisplayed()
    }

    @Test
    fun `buttons move the playhead by one frame`() {
        insert(media(Kind.Video))
        show()
        val back = compose.onNodeWithContentDescription("Oynatma çizgisini bir kare geri al")
        val forward = compose.onNodeWithContentDescription("Oynatma çizgisini bir kare ileri al")
        back.assertIsNotEnabled()
        repeat(2) { forward.performClick() }
        assertEquals(2L, vm.playhead)
        assertEquals(2L, engine.frame)
        back.performClick()
        assertEquals(1L, vm.playhead)
        compose.runOnIdle { vm.seek(60) }
        forward.assertIsNotEnabled()
    }

    @Test
    fun `holding a frame button keeps going`() {
        insert(media(Kind.Video))
        show()
        val forward = compose.onNodeWithContentDescription("Oynatma çizgisini bir kare ileri al")
        compose.mainClock.autoAdvance = false
        forward.performTouchInput { down(center) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        val frame = vm.playhead
        assertTrue("frame $frame", frame in 10L..30L)
        // Letting go is not one more step, and nothing moves after it.
        forward.performTouchInput { up() }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(frame, vm.playhead)
        compose.mainClock.autoAdvance = true
        forward.performClick()
        assertEquals(frame + 1, vm.playhead)
    }

    private val timeField get() = compose.onNodeWithTag("time field")

    private fun typeTime(figures: String) {
        compose.onNodeWithTag("timecode").performClick()
        // One at a time, as from a keyboard.
        for (figure in figures) timeField.performTextInput("$figure")
    }

    /** Lets the keyboard come up to [height] pixels, or go away at 0. */
    private fun keyboard(height: Int) {
        compose.runOnUiThread {
            val insets = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, height))
                .setVisible(WindowInsetsCompat.Type.ime(), height > 0).build()
            activity.window.decorView.dispatchApplyWindowInsets(insets.toWindowInsets()!!)
        }
        compose.waitForIdle()
    }

    private val activity
        get() = (compose.onNodeWithTag("timecode bar").fetchSemanticsNode().root as ViewRootForTest).view.context as ComponentActivity

    @Test
    fun `a typed time is where it goes`() {
        longFilm()
        show()
        typeTime("15x03")
        timeField.assert(hasText("00:15:03"))
        assertEquals(0L, vm.playhead)
        timeField.performImeAction()
        assertEquals(15L * 30 + 3, vm.playhead)
        assertEquals(15L * 30 + 3, engine.frame)
        timeField.assertDoesNotExist()
        compose.onNodeWithTag("timecode").assert(hasText("00:15:03"))
        // With hours, and no more figures than a timecode has.
        typeTime("101000999")
        timeField.assert(hasText("10:10:00:99"))
        timeField.performTextClearance()
        timeField.performTextInput("1000002")
        timeField.assert(hasText("1:00:00:02"))
        timeField.performImeAction()
        assertEquals(3600L * 30 + 2, vm.playhead)
    }

    @Test
    fun `a typed time past the end goes to the end`() {
        insert(media(Kind.Video))
        show()
        typeTime("9900")
        timeField.performImeAction()
        assertEquals(60L, vm.playhead)
    }

    @Test
    fun `without figures the time stays`() {
        insert(media(Kind.Video))
        show()
        compose.runOnIdle { vm.seek(42) }
        typeTime("")
        timeField.assert(hasText("00:01:12"))
        timeField.performImeAction()
        assertEquals(42L, vm.playhead)
        timeField.assertDoesNotExist()
    }

    @Test
    fun `typing a time pauses first`() {
        insert(media(Kind.Video))
        show()
        // The screen never rests while it plays.
        compose.mainClock.autoAdvance = false
        vm.togglePlay()
        engine.seek(17)
        typeTime("")
        compose.mainClock.autoAdvance = true
        assertEquals(false, engine.playing)
        assertEquals(false, vm.playing)
        assertEquals(17L, vm.playhead)
        timeField.assertIsFocused()
    }

    @Test
    fun `going back or somewhere else gives up the typed time`() {
        insert(media(Kind.Video))
        show()
        typeTime("15")
        compose.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
        timeField.assertDoesNotExist()
        assertEquals(0L, vm.playhead)

        typeTime("15")
        compose.onNodeWithTag("ruler").tapFrame(20)
        timeField.assertDoesNotExist()
        assertEquals(20L, vm.playhead)

        typeTime("15")
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("Oynat").performClick()
        assertTrue(vm.playing)
        compose.runOnIdle { vm.togglePlay() }
        compose.mainClock.autoAdvance = true
        timeField.assertDoesNotExist()
    }

    @Test
    fun `another field gives up the typed time`() {
        show()
        compose.onNodeWithContentDescription("Metin ekle").performClick()
        typeTime("15")
        compose.onNodeWithTag("text field").performClick()
        timeField.assertDoesNotExist()
        compose.onNodeWithTag("text field").assertIsFocused()
        assertEquals(0L, vm.playhead)
    }

    @Test
    fun `putting the keyboard away gives up the typed time`() {
        insert(media(Kind.Video))
        show()
        typeTime("15")
        keyboard(600)
        timeField.assert(hasText("00:00:15"))
        keyboard(0)
        timeField.assertDoesNotExist()
        assertEquals(0L, vm.playhead)
    }

    @Test
    @Config(qualifiers = "tr-w360dp-h640dp-xhdpi")
    fun `the keyboard does not turn the screen of a small phone sideways`() {
        insert(media(Kind.Video))
        show()
        typeTime("15")
        keyboard(600)
        val bar = compose.onNodeWithTag("timecode bar").fetchSemanticsNode().boundsInRoot
        assertEquals(720f, bar.width)
        // Everything that is needed to type stays above the keyboard.
        assertTrue("$bar", bar.bottom <= 1280 - 600)
        timeField.assertIsFocused()
    }

    @Test
    fun `an empty project has no time to go to`() {
        show()
        compose.onNodeWithTag("timecode").assertIsNotEnabled()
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
    fun `undoing while a title is edited brings its words back for good`() {
        val title = session.apply(Command.InsertText(TextStyle("Bir"), null, 0))!!
        show()
        compose.runOnIdle {
            vm.select(title)
            vm.open(Panel.Text)
        }
        val field = compose.onNodeWithTag("text field")
        field.performTextReplacement("İki")
        compose.onNodeWithContentDescription("Geri al").performClick()
        field.assert(hasText("Bir"))
        compose.onNodeWithContentDescription("Yinele").performClick()
        field.assert(hasText("İki"))
        // The project keeps the last words while there are none.
        field.performTextClearance()
        compose.onNodeWithContentDescription("Geri al").performClick()
        field.assert(hasText("Bir"))
        compose.onNodeWithContentDescription("Kalın").performClick()
        view.clip(title)!!.style!!.let { assertEquals("Bir" to true, it.text to it.bold) }
    }

    @Test
    fun `a track without room says so`() {
        val hours = 3600 * 1_000_000L
        val sound = session.apply(Command.AddAsset(Asset(kind = Kind.Audio, uri = "content://long", name = "l", durationUs = 13 * hours)))!!
        val (first, second) = insert(sound) to insert(sound)
        show()
        val track = view.trackOf(first)!!.id
        assertNotEquals(track, view.trackOf(second)!!.id)
        compose.runOnIdle { vm.run(Command.MoveClip(second, track, 0)) }
        compose.onNodeWithText("24 saat", substring = true).assertIsDisplayed()
        assertNotEquals(track, view.trackOf(second)!!.id)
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
        settle { saved != null }
        assertTrue(saved!!.contains("\"tracks\":[{"))
    }

    /** Waits for what happens on another thread. */
    private fun settle(done: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000
        while (!done()) {
            check(System.nanoTime() < end) { "It never came" }
            Thread.sleep(5)
            compose.waitForIdle()
        }
    }

    @Test
    fun `saving does not hold up the screen`() {
        val by = AtomicReference<Thread>()
        show(save = { by.set(Thread.currentThread()) })
        compose.onNodeWithContentDescription("Metin ekle").performClick()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        settle { by.get() != null }
        assertNotEquals(Looper.getMainLooper().thread, by.get())
    }

    @Test
    fun `a slow save never puts back what was there before a later one`() {
        val (begun, go) = CountDownLatch(1) to CountDownLatch(1)
        val written = Collections.synchronizedList(mutableListOf<String>())
        show(save = {
            if (begun.count > 0) {
                begun.countDown()
                go.await(5, TimeUnit.SECONDS)
            }
            written += it
        })
        compose.onNodeWithContentDescription("Metin ekle").performClick()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertTrue(begun.await(10, TimeUnit.SECONDS))
        compose.runOnIdle { vm.addText("Sonraki") }
        thread {
            Thread.sleep(200)
            go.countDown()
        }
        assertTrue(compose.runOnIdle { vm.pauseAndSave() })
        settle { written.size == 2 }
        assertTrue(written.last().contains("Sonraki"))
    }

    @Test
    fun `what cannot be saved is said, kept and tried again`() {
        var full = true
        show(save = { if (full) throw IOException("No space left on device") else saved = it })
        compose.onNodeWithContentDescription("Metin ekle").performClick()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        settle { vm.notice != null }
        // Also while the title is being typed.
        compose.onNodeWithTag("text field").assertExists()
        compose.onNodeWithText("Proje kaydedilemedi", substring = true).assertIsDisplayed()
        assertFalse(compose.runOnIdle { vm.pauseAndSave() })
        full = false
        assertTrue(compose.runOnIdle { vm.pauseAndSave() })
        assertTrue(saved!!.contains("\"tracks\":[{"))
        // Nothing is left to write.
        full = true
        assertTrue(compose.runOnIdle { vm.pauseAndSave() })
    }

    private companion object {
        val TRACK_HEIGHT_DP = app.salep.editor.ui.editor.TrackHeight.value
    }
}
