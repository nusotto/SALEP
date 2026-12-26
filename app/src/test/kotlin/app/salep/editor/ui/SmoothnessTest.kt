package app.salep.editor.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performTouchInput
import app.salep.editor.core.Kind
import app.salep.editor.core.Sound
import org.junit.Assert.assertEquals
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
}
