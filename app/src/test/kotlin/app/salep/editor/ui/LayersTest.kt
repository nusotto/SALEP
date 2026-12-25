package app.salep.editor.ui

import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import app.salep.editor.core.Command
import app.salep.editor.core.Kind
import app.salep.editor.core.Placement
import app.salep.editor.core.TrackFlag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Tracks as layers: which lies over which, what they are called, and how clips get from one to another. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "tr-w400dp-h860dp-xhdpi")
class LayersTest : EditorBench() {
    private fun trackOf(clip: Int) = view.trackOf(clip)!!

    private fun order() = view.tracks.map { it.id }

    private fun flag(track: Int, flag: TrackFlag, on: Boolean = true) = session.apply(Command.SetTrack(track, flag, on))

    /** Long-presses the middle and drags by whole frames and by rows, then [rest]s there before letting go. */
    private fun SemanticsNodeInteraction.carry(frames: Float, rows: Float, rest: Int = 0) = performTouchInput {
        val dx = frames * 1600 / vm.timeline.samplesPerPx
        val dy = rows * 56 * density
        down(Offset(width / 4f, centerY))
        advanceEventTime(viewConfiguration.longPressTimeoutMillis + 50)
        repeat(8) { moveBy(Offset(dx / 8, dy / 8)) }
        repeat(rest) { moveBy(Offset.Zero, 16) }
        up()
    }

    /** So many pictures over each other, bottom to top. */
    private fun pile(count: Int): List<Int> = media(Kind.Image).let { picture -> List(count) { insert(picture) } }

    @Test
    fun `a video among pictures can be silenced from the header`() {
        val still = insert(media(Kind.Image))
        val both = trackOf(still).id
        val film = insert(media(Kind.Video, sound = true), frame = 200, track = both)
        show()
        compose.onNodeWithTag("visible $both").performClick()
        assertTrue("hiding is not silencing", view.hasSound)
        compose.onNodeWithTag("muted $both").performClick()
        assertTrue(trackOf(film).muted && !trackOf(film).visible)
        assertEquals(false, view.hasSound)
        compose.onNodeWithTag("track $both").performClick()
        compose.onNodeWithText("Sessiz").performClick()
        assertEquals(false, trackOf(film).muted)
    }

    @Test
    fun `a track without sound has nothing to silence`() {
        val track = trackOf(insert(media(Kind.Video))).id
        show()
        compose.onNodeWithTag("muted $track").assertDoesNotExist()
        compose.onNodeWithTag("track $track").performClick()
        compose.onNodeWithText("Sessiz").assertDoesNotExist()
    }

    @Test
    fun `a locked layer lets the finger through`() {
        val (below, above) = pile(2)
        for (clip in listOf(below, above)) session.apply(Command.SetPlacement(clip, Placement(scale = 500), 0))
        flag(trackOf(above).id, TrackFlag.Locked)
        show()
        val preview = compose.onNodeWithTag("preview")
        preview.performTouchInput { click(center) }
        assertEquals(below, vm.selected)
        preview.performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(0f, height / 40f)) }
            up()
        }
        assertTrue(now(below).placement.y > 600)
        assertEquals(500, now(above).placement.y)
        // With nothing else there it is still what the finger means.
        flag(trackOf(below).id, TrackFlag.Visible, false)
        preview.performTouchInput { click(center) }
        assertEquals(above, vm.selected)
    }

    @Test
    fun `a clip between two tracks gets one of its own`() {
        val (low, high) = pile(2)
        val tracks = order()
        val other = insert(media(Kind.Image), frame = 200, track = tracks[1])
        show()
        // From the middle of the upper row to the line below it.
        compose.onNodeWithTag("clip $high").carry(frames = 3f, rows = 0.5f)
        assertEquals(listOf(tracks[0], trackOf(high).id, tracks[1]), order())
        assertEquals(at(3), now(high).startSample)
        assertEquals(listOf(low, high, other), view.tracks.map { it.clips.single().id })
        undo()
        assertEquals(tracks, order())
    }

    @Test
    fun `above everything there is room for one more`() {
        val (low, high) = pile(2)
        show()
        compose.onNodeWithTag("clip $low").carry(frames = 0f, rows = -1.5f)
        assertEquals(listOf(high, low), view.tracks.map { it.clips.single().id })
    }

    @Test
    fun `a clip that moves in time only stays on its track`() {
        val (_, high) = pile(2)
        val tracks = order()
        insert(media(Kind.Image), frame = 200, track = tracks[1])
        show()
        compose.onNodeWithTag("clip $high").performTouchInput {
            // At the very edge of the row, and not quite level.
            down(Offset(width / 4f, height - 2f))
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 50)
            repeat(8) { moveBy(Offset(10 * 1600f / vm.timeline.samplesPerPx / 8, density)) }
            up()
        }
        assertEquals(tracks, order())
        assertEquals(at(10), now(high).startSample)
    }

    @Test
    fun `a clip alone on its track stays there at the edges`() {
        val (_, high) = pile(2)
        val tracks = order()
        show()
        compose.onNodeWithTag("clip $high").carry(frames = 5f, rows = 0.5f)
        assertEquals(tracks, order())
        assertEquals(at(5), now(high).startSample)
    }

    @Test
    fun `the tracks scroll under a clip that is held at the edge`() {
        val clips = pile(9)
        val bottom = order().first()
        show()
        assertEquals(0, vm.timeline.rows.value)
        val lanes = vm.timeline.rowsHeight / (56 * compose.density.density)
        assertTrue("$lanes rows in sight", lanes < 8)
        // Past everything that is in sight, and wait.
        compose.onNodeWithTag("clip ${clips.last()}").carry(frames = 100f, rows = lanes, rest = 200)
        assertEquals(vm.timeline.rows.maxValue, vm.timeline.rows.value)
        assertEquals(clips.last(), view.tracks.first().clips.last().id)
    }

    @Test
    fun `the tracks scroll under a track that is held at the edge`() {
        pile(9)
        val top = order().last()
        show()
        val handle = compose.onNodeWithTag("handle $top")
        // It would never come to rest while the finger is down.
        compose.mainClock.autoAdvance = false
        handle.performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(0f, vm.timeline.rowsHeight / 10f)) }
        }
        // Lets the screen hear of the drag, which no frame has told it yet.
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(3_000)
        handle.performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(vm.timeline.rows.maxValue, vm.timeline.rows.value)
        assertEquals(top, order().first())
    }

    @Test
    fun `a clip that is held in sight scrolls nothing`() {
        val clips = pile(9)
        show()
        compose.onNodeWithTag("clip ${clips.last()}").carry(frames = 100f, rows = 0f, rest = 60)
        compose.onNodeWithTag("clip ${clips[7]}").carry(frames = 100f, rows = 1f, rest = 60)
        assertEquals(0, vm.timeline.rows.value)
    }

    @Test
    fun `the menu moves a track up and down`() {
        pile(3)
        val (low, middle, high) = order()
        show()
        fun choose(track: Int, text: String) {
            compose.onNodeWithTag("track $track").performClick()
            compose.onNodeWithText(text).performClick()
            compose.waitForIdle()
        }
        choose(low, "Yukarı taşı")
        assertEquals(listOf(middle, low, high), order())
        choose(high, "Aşağı taşı")
        assertEquals(listOf(middle, high, low), order())
        compose.onNodeWithTag("track $low").performClick()
        compose.onNodeWithText("Yukarı taşı").assertIsNotEnabled()
    }

    @Test
    fun `a screen reader can move a track`() {
        pile(2)
        val (low, high) = order()
        show()
        fun actions(track: Int) = compose.onNodeWithTag("handle $track").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Yukarı taşı"), actions(low).map { it.label })
        compose.runOnIdle { actions(low).single().action() }
        assertEquals(listOf(high, low), order())
    }

    @Test
    fun `a track gets a name and loses it again`() {
        val track = trackOf(insert(media(Kind.Video))).id
        show()
        fun name(name: String) {
            compose.onNodeWithTag("track $track").performClick()
            compose.onNodeWithText("Yeniden adlandır").performClick()
            compose.onNodeWithTag("new name").performTextReplacement(name)
            compose.onNodeWithText("Kaydet").performClick()
            compose.waitForIdle()
        }
        name("Logo")
        assertEquals("Logo", view.tracks.single().name)
        compose.onNodeWithContentDescription("Logo kanalını kilitle").assertExists()
        name("")
        compose.onNodeWithContentDescription("V1 kanalını kilitle").assertExists()
    }

    @Test
    fun `deleting a track with clips says so`() {
        val (low, high) = pile(2).map { trackOf(it).id }
        session.apply(Command.AddTrack(Kind.Text))
        val bare = order().last()
        show()
        fun delete(track: Int) {
            compose.onNodeWithTag("track $track").performClick()
            compose.onNodeWithText("Kanalı sil").performClick()
            compose.waitForIdle()
        }
        delete(bare)
        assertEquals(null, vm.notice)
        delete(low)
        compose.onNodeWithText("G1 kanalı klipleriyle silindi", substring = true).assertExists()
        assertEquals(listOf(high), order())
    }

    @Test
    fun `media beside a locked main track says where it went`() {
        session.apply(Command.SetMagnet(true))
        val main = trackOf(insert(media(Kind.Video))).id
        flag(main, TrackFlag.Locked)
        show(Shelf(kind = Kind.Image))
        fun add(over: Boolean) {
            compose.runOnIdle { vm.addMedia(listOf(Uri.parse("content://media/1")), over) }
            compose.waitForIdle()
            assertNotEquals(main, trackOf(vm.selected).id)
        }
        add(over = true)
        assertEquals("that is what was asked for", null, vm.notice)
        add(over = false)
        compose.onNodeWithText("Ana kanal kilitli", substring = true).assertExists()
    }

    @Test
    fun `both buttons of a layer with sound can be hit`() {
        val track = trackOf(insert(media(Kind.Video, sound = true))).id
        show()
        val eye = compose.onNodeWithTag("visible $track").getBoundsInRoot()
        val speaker = compose.onNodeWithTag("muted $track").getBoundsInRoot()
        assertTrue("$eye $speaker", eye.bottom <= speaker.top)
        for (box in listOf(eye, speaker)) assertTrue("$box", (box.bottom - box.top).value >= 27.5f)
    }
}
