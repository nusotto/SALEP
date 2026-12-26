package app.salep.editor.ui

import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.IntSize
import app.salep.editor.core.Command
import app.salep.editor.core.Kind
import app.salep.editor.core.Sound
import app.salep.editor.core.TextStyle
import app.salep.editor.ui.editor.EditorViewModel
import app.salep.editor.ui.editor.Largest
import app.salep.editor.ui.editor.Overview
import app.salep.editor.ui.editor.Panel
import app.salep.editor.ui.theme.SalepTheme
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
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
        for (panel in listOf(Panel.Place, Panel.Motion, Panel.Speed, Panel.Sound, Panel.Crop)) {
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

    /** Opens the panel for cropping, and has the first picture in it. */
    private fun crop(kind: Kind, library: Gallery): Int {
        val clip = insert(media(kind))
        show(library)
        compose.runOnIdle { vm.select(clip); vm.open(Panel.Crop) }
        compose.waitForIdle()
        assertEquals("there is no reason to wait", listOf(0L), library.stills)
        library.stills.clear()
        return clip
    }

    private fun twentyFastSteps() = repeat(20) {
        compose.runOnIdle { vm.seek(vm.playhead + 1) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(48)
    }

    @Test
    fun `the picture to crop is fetched once the playhead rests`() {
        val library = Gallery()
        val film = crop(Kind.Video, library)
        twentyFastSteps()
        assertEquals("on the way", emptyList<Long>(), library.stills)
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(listOf(now(film).sourceUsAt(at(20))), library.stills)
    }

    @Test
    fun `a photo to crop is fetched once and for all`() {
        val library = Gallery()
        crop(Kind.Image, library)
        twentyFastSteps()
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(emptyList<Long>(), library.stills)
    }

    @Test
    fun `no picture to crop is fetched while the film plays`() {
        val still = StillEngine()
        engine = still
        val library = Gallery()
        val film = crop(Kind.Video, library)
        // It would never come to rest while the film plays.
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { vm.togglePlay() }
        repeat(20) {
            still.frame++
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(200)
        }
        assertEquals(20L, vm.playhead)
        assertEquals(emptyList<Long>(), library.stills)
        compose.runOnUiThread { vm.togglePlay() }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(listOf(now(film).sourceUsAt(at(20))), library.stills)
    }

    @Test
    fun `thumbnails wait for the finger`() {
        insert(media(Kind.Video))
        val library = Gallery()
        show(library)

        /** Drawing tells what is needed. */
        fun pass(ms: Long) {
            draw()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        }
        repeat(20) {
            compose.runOnIdle { vm.seek(vm.playhead + 1) }
            pass(150)
        }
        assertEquals(emptyList<Long>(), library.stills)
        repeat(3) { pass(150) }
        assertTrue("${library.stills}", library.stills.isNotEmpty())
    }

    /** Or the engine would open its window again for every step of the keyboard. */
    @Test
    fun `the keyboard does not change the size of the picture`() {
        val largest = Largest()
        val film = 16 / 9f
        assertEquals(IntSize(1080, 608), largest.of(IntSize(1080, 900), film))
        assertEquals(IntSize(1080, 608), largest.of(IntSize(1080, 300), film))
        // More room than ever, and a film of another shape.
        assertEquals(IntSize(1600, 900), largest.of(IntSize(2200, 900), film))
        assertEquals(IntSize(506, 900), largest.of(IntSize(1080, 900), 9 / 16f))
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
