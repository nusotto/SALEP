package app.salep.editor.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performTouchInput
import app.salep.editor.core.Command
import app.salep.editor.core.Kind
import app.salep.editor.core.Sound
import app.salep.editor.core.TextStyle
import app.salep.editor.ui.editor.EditorViewModel
import app.salep.editor.ui.editor.Overview
import app.salep.editor.ui.editor.Panel
import app.salep.editor.ui.theme.SalepTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the screen leaves alone. Whatever it does again without need is time that a frame does not have. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "tr-w411dp-h891dp-xhdpi")
class SmoothnessTest : EditorBench() {
    /** How often what runs because of [body]. */
    private fun during(body: () -> Unit): Map<String, Int> {
        compose.waitForIdle()
        return Recompositions.during {
            compose.runOnIdle(body)
            compose.waitForIdle()
        }
    }

    /** What runs because of ten steps of the playhead, one at a time. */
    private fun tenSteps(): Map<String, Int> {
        compose.waitForIdle()
        return Recompositions.during {
            repeat(10) {
                compose.runOnIdle { vm.seek(vm.playhead + 1) }
                compose.waitForIdle()
            }
        }
    }

    /** So many clips of two seconds, one after another on a track of their own. */
    private fun row(kind: Kind, count: Int): List<Int> {
        val file = media(kind, sound = true)
        val first = insert(file)
        val track = view.trackOf(first)!!.id
        return listOf(first) + (1L until count).map { insert(file, it * 60, track) }
    }

    @Test
    fun `an edit rebuilds only the clip it changed`() {
        val film = row(Kind.Video, 4).first()
        row(Kind.Audio, 4)
        show()
        compose.runOnIdle { vm.select(film) }
        val ran = during { vm.setSound(Sound(volume = 500)) }
        assertEquals("$ran", 1, ran.getValue("Clip"))
        assertEquals("$ran", 1, ran.getValue("Lane"))
        assertTrue("$ran", ran.getValue("TrackHeader") <= 1)
    }

    /** The clips that there is something on the screen for. */
    private fun built(): List<String> {
        val clips = SemanticsMatcher("is a clip") { it.config.getOrNull(SemanticsProperties.TestTag).orEmpty().startsWith("clip ") }
        return compose.onAllNodes(clips, useUnmergedTree = true).fetchSemanticsNodes().map { it.config[SemanticsProperties.TestTag] }
    }

    @Test
    fun `clips out of sight are not built`() {
        val film = row(Kind.Video, 200)
        show()
        clip(film[0]).assertIsDisplayed()
        assertTrue("${built()}", built().size <= 8)
        compose.runOnIdle { vm.seek(150 * 60 + 30) }
        clip(film[150]).assertIsDisplayed()
        assertTrue("${built()}", built().size <= 8)
    }

    @Test
    fun `a dragged clip stays while the timeline moves on`() {
        val title = insert(media(Kind.Image))
        row(Kind.Audio, 40)
        show()
        // It would never come to rest while the finger is down.
        compose.mainClock.autoAdvance = false
        clip(title).performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 50)
            moveBy(Offset(1f, 0f))
        }
        compose.runOnUiThread { vm.seek(1800) }
        compose.mainClock.advanceTimeBy(100)
        clip(title).performTouchInput {
            moveBy(Offset(-1f, 0f))
            up()
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(at(1800), now(title).startSample)
    }

    @Test
    fun `a step of the playhead rebuilds nothing but the time`() {
        val film = row(Kind.Video, 4).first()
        session.apply(Command.SetKey(film, 0, true))
        show()
        compose.runOnIdle { vm.seek(10) }
        assertEquals("nothing selected", mapOf("Now" to 10), tenSteps())
        compose.runOnIdle { vm.select(film) }
        assertEquals("on a clip with a key", mapOf("Now" to 10), tenSteps())
    }

    @Test
    fun `the panels rest while the playhead moves`() {
        val film = row(Kind.Video, 1).first()
        show()
        compose.runOnIdle { vm.select(film); vm.seek(1) }
        for (panel in listOf(Panel.Place, Panel.Motion, Panel.Speed, Panel.Sound)) {
            compose.runOnIdle { vm.open(panel) }
            assertEquals("$panel", mapOf("Now" to 10), tenSteps())
        }
    }

    @Test
    fun `the overview draws the clips once`() {
        row(Kind.Video, 20)
        vm = EditorViewModel(session, engine, Shelf()) {}
        val tracks = Watched(view.tracks)
        compose.setContent { SalepTheme { Overview(vm, view.copy(tracks = tracks)) } }
        draw()
        assertTrue("${tracks.looks}", tracks.looks > 0)
        tracks.looks = 0
        repeat(10) {
            compose.runOnIdle { vm.seek(vm.playhead + 1) }
            draw()
        }
        assertEquals(0, tracks.looks)
    }

    @Test
    fun `a title is measured once`() {
        val title = session.apply(Command.InsertText(TextStyle("Salep"), null, 0))!!
        show()
        val style = now(title).style!!
        assertNotNull(vm.textSize(style))
        assertSame(vm.textSize(style), vm.textSize(style.copy()))
        assertNotEquals(vm.textSize(style), vm.textSize(style.copy(size = style.size * 2)))
    }
}
