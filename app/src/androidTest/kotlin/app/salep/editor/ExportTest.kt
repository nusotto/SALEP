package app.salep.editor

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import app.salep.editor.core.Command
import app.salep.editor.core.FrameRate
import app.salep.editor.core.Kind
import app.salep.editor.core.Placement
import app.salep.editor.core.TextStyle
import app.salep.editor.media.ExportState
import app.salep.editor.media.Exporter
import java.io.File
import java.io.FileNotFoundException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exports with the device's real codecs and reads the films back. */
@RunWith(AndroidJUnit4::class)
class ExportTest {
    private fun frames(film: File, indices: List<Int>): List<Bitmap> = MediaMetadataRetriever().run {
        setDataSource(film.path)
        indices.map { getFrameAtIndex(it)!! }.also { release() }
    }

    @Test
    fun everyFrameIsTheRightOne() {
        val p = project(320, 180, FrameRate(30, 1))
        val clip = p.put("counter.mp4", 0)
        assertEquals(90L, p.state.value.durationFrames)
        // Cut out half a second and close up, so that frame 30 jumps to source time 1.5 s.
        val rest = p.apply(Command.Split(clip, p.rate.frameToSample(45)))!!
        p.apply(Command.TrimEnd(clip, p.rate.frameToSample(30)))
        val track = p.state.value.trackOf(rest)!!.id
        p.apply(Command.MoveClip(rest, track, p.rate.frameToSample(30)))
        assertEquals(75L, p.state.value.durationFrames)

        val film = p.export()
        val times = sampleTimes(film, "video/")
        assertEquals(75, times.size)
        times.sorted().forEachIndexed { i, us -> assertEquals("frame $i", i * 1_000_000L / 30, us, 40) }

        val checked = listOf(0, 1, 2, 5, 6, 7, 28, 29, 30, 31, 44, 60, 73, 74)
        val expected = checked.map { f -> (if (f < 30) f else f + 15) * 25 / 30 }
        assertEquals(expected, frames(film, checked).map { it.number() })
    }

    @Test
    fun soundStaysOnItsSample() {
        val p = project(320, 180, FrameRate(30_000, 1001))
        p.put("counter.mp4", 0)
        // The click sits at 0.5 s in this file, so at half a second after frame 30.
        p.put("click.flac", 30)
        p.put("click.mp3", 60)
        val film = p.export()
        val packets = sampleTimes(film, "audio/").map { (it * 48_000 + 500_000) / 1_000_000 }
        assertEquals("packets follow each other without gaps", packets.indices.map { it * 1024L }, packets)
        val sound = loudness(film)
        fun onset(near: Long) = sound.first { (us, level) -> us > near - 100_000 && level > 3_000 }.first
        assertEquals("from the video's 44.1 kHz track", 1_000_000, onset(1_000_000), 1_500)
        assertEquals("from the FLAC file", 1_501_000, onset(1_501_000), 1_500)
        assertEquals("from the MP3 file", 2_502_000, onset(2_502_000), 1_500)
        assertEquals("quiet before", true, sound.none { (us, level) -> us < 990_000 && level > 300 })
    }

    @Test
    fun layersAreTurnedPlacedAndStacked() {
        val p = project(640, 360, FrameRate(24, 1))
        // Red with blue in the top left, to be shown turned clockwise: blue moves to the top right.
        val video = p.put("turned.mp4", 0)
        // Green with yellow in the top left, taken with a turned camera: likewise.
        val photo = p.put("photo.jpg", 0)
        p.apply(Command.SetPlacement(video, Placement(250, 500, 1000)))
        p.apply(Command.SetPlacement(photo, Placement(750, 500, 1000)))
        val style = TextStyle("M", size = 200, color = 0xFFFFFFFF, background = 0xFF000000)
        val text = p.apply(Command.InsertText(style, null, 0))!!
        p.apply(Command.SetPlacement(text, Placement(500, 500, 1000)))
        assertEquals(listOf(Kind.Video, Kind.Image, Kind.Text), p.state.value.tracks.map { it.kind })

        val picture = frames(p.export(), listOf(3)).single()
        fun check(what: String, color: Int, x: Int, y: Int) {
            val seen = picture.getPixel(x, y)
            assertTrue("$what at $x, $y is ${Integer.toHexString(seen)}", near(color, seen))
        }
        // Turned, the video is 90 × 160, so 202 wide when it is as high as the canvas.
        check("video, top right", Color.BLUE, 160 + 50, 60)
        check("video, top left", Color.RED, 160 - 50, 60)
        check("video, bottom right", Color.RED, 160 + 50, 300)
        // Turned, the photo is 300 × 400, so 270 wide.
        check("photo, top right", Color.YELLOW, 480 + 70, 60)
        check("photo, bottom right", 0xFF008000.toInt(), 480 + 70, 300)
        check("photo, top left", 0xFF008000.toInt(), 480 - 40, 60)
        check("beside the pictures", Color.BLACK, 20, 180)
        val row = (270..370).map { picture.getPixel(it, 180) }
        assertTrue("white letters on a black box", row.any { near(Color.WHITE, it) } && row.any { near(Color.BLACK, it) })
    }

    @Test
    fun aFileThatIsGoneStopsTheFilm() {
        for (name in listOf("counter.mp4", "photo.jpg", "click.flac")) {
            val p = project(320, 180, FrameRate(30, 1))
            p.put(name, 0)
            File(context.cacheDir, name).delete()
            assertThrows(name, FileNotFoundException::class.java) { p.export() }
        }
    }

    private fun assertEquals(what: String, expected: Long, actual: Long, slack: Long) =
        assertTrue("$what: expected $expected, was $actual", actual in expected - slack..expected + slack)

    /** Android ends exports after some hours in the background. Here it does so after seconds. */
    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.VANILLA_ICE_CREAM)
    fun runningOutOfTimeIsExplained() {
        val limit = "activity_manager media_processing_fgs_timeout_duration"
        val p = project(320, 180, FrameRate(30, 1))
        val clip = p.apply(Command.InsertText(TextStyle("Salep"), null, 0))!!
        p.apply(Command.TrimEnd(clip, p.rate.frameToSample(200_000)))
        shell("device_config put $limit 5000")
        try {
            // The second time there is no time left to begin with.
            for (attempt in 1..2) {
                Exporter.start(context, p.state.value, p.save())
                val end = SystemClock.elapsedRealtime() + 120_000
                while (Exporter.state.value is ExportState.Running && SystemClock.elapsedRealtime() < end) Thread.sleep(100)
                assertEquals("attempt $attempt", ExportState.Failed(R.string.export_stopped), Exporter.state.value)
                Exporter.dismiss()
            }
        } finally {
            Exporter.cancel()
            shell("device_config delete $limit")
        }
    }
}
