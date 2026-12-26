package app.salep.editor.ui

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
}
