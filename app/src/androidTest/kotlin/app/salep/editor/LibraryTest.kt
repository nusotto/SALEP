package app.salep.editor

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.salep.editor.media.DeviceLibrary
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What the timeline shows of real files. */
@RunWith(AndroidJUnit4::class)
class LibraryTest {
    private val library = DeviceLibrary(context)

    @Test
    fun loudnessIsMeasuredWhereItIs() = runBlocking {
        // Quiet, but for a click after one second in the video and after half of one in the sound.
        for ((name, click) in listOf("counter.mp4" to 100, "click.flac" to 50, "click.mp3" to 50)) {
            val asset = open(name)
            val loud = library.loudness(asset, 0, 6000)!!.map { it.toInt() and 0xFF }
            assertEquals(name, 6000, loud.size)
            assertTrue("$name is over", loud.drop((asset.durationUs / 10_000).toInt() + 10).all { it == 0 })
            assertTrue("$name before", loud.take(click - 1).all { it < 10 })
            assertTrue("$name there", loud.subList(click - 1, click + 2).max() > 40)
            // The same from further on, as for the next stretch of a long file.
            val later = library.loudness(asset, click - 10L, 20)!!.map { it.toInt() and 0xFF }
            assertEquals(name, loud.subList(click - 10, click + 10).indexOfFirst { it > 40 }, later.indexOfFirst { it > 40 })
        }
        assertNull("no sound in there", library.loudness(open("photo.jpg"), 0, 100))
    }

    @Test
    fun stillsShowTheFrameThatWasAskedFor() = runBlocking {
        val film = open("counter.mp4")
        // 25 frames a second.
        for (frame in listOf(0, 7, 31, 60)) {
            assertEquals(frame, library.still(film, frame * 40_000L, 90, exact = true)!!.number())
        }
        val photo = library.still(open("photo.jpg"), 0, 100, exact = false)!!
        assertEquals("upright and no larger than needed", 75 to 100, photo.width to photo.height)
    }
}
