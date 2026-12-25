package app.salep.editor

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import app.salep.editor.core.Command
import app.salep.editor.core.Crop
import app.salep.editor.core.FrameRate
import app.salep.editor.core.Kind
import app.salep.editor.core.Placement
import app.salep.editor.core.TextStyle
import app.salep.editor.core.Transition
import app.salep.editor.core.TransitionKind
import app.salep.editor.media.ExportState
import app.salep.editor.media.Exporter
import app.salep.editor.media.FilmSettings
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

    /** All in one go, which is faster than one by one. */
    private fun allFrames(film: File): List<Bitmap> = MediaMetadataRetriever().run {
        setDataSource(film.path)
        getFramesAtIndex(0, sampleTimes(film, "video/").size).also { release() }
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
    fun aFasterAndAStandingClipShowTheRightFrames() {
        val p = project(320, 180, FrameRate(30, 1))
        val clip = p.put("counter.mp4", 0)
        p.apply(Command.SetSpeed(clip, 2000))
        assertEquals(45L, p.state.value.durationFrames)
        // From frame 20 on the picture stands still for ten frames, then the rest goes on.
        val still = p.apply(Command.Freeze(clip, p.rate.frameToSample(20)))!!
        p.apply(Command.TrimEnd(still, p.rate.frameToSample(30)))
        val rest = p.state.value.tracks.flatMap { it.clips }.single { it.id != clip && it.id != still }
        p.apply(Command.MoveClip(rest.id, p.state.value.trackOf(rest.id)!!.id, p.rate.frameToSample(30)))
        assertEquals(55L, p.state.value.durationFrames)

        val film = p.export()
        fun source(frame: Int) = frame * 2 * 25 / 30
        val expected = (0 until 55).associateWith { f -> source(if (f < 20) f else if (f < 30) 20 else f - 10) }
        val pictures = allFrames(film)
        assertEquals(expected, pictures.indices.associateWith { pictures[it].number() })
        // What was heard after a second now comes after half of one.
        val onset = loudness(film).first { (_, level) -> level > 3_000 }.first
        assertEquals("sound at twice the speed", 500_000, onset, 30_000)
    }

    @Test
    fun aFilmCanHaveAnotherSizeAndRate() {
        val p = project(320, 180, FrameRate(30, 1))
        p.put("counter.mp4", 0)
        for ((width, height, rate) in listOf(Triple(640, 360, FrameRate(60, 1)), Triple(320, 180, FrameRate(24, 1)))) {
            val film = allFrames(p.export(FilmSettings(width, height, rate)))
            assertEquals("three seconds", 3 * rate.num, film.size)
            assertEquals(width to height, film[0].width to film[0].height)
            // The same moments of the project, which has 30 frames a second, of a file with 25.
            val expected = film.indices.map { it * 30 / rate.num * 25 / 30 }
            assertEquals("at ${rate.num}", expected, film.map { it.number() })
        }
    }

    @Test
    fun bothClipsRunOnInATransition() {
        val p = project(320, 180, FrameRate(30, 1))
        p.passes(10)
        val film = allFrames(p.export())
        assertEquals("no longer than without", 90, film.size)
        fun source(frame: Int) = frame * 25 / 30
        val expected = mapOf(
            24 to (source(24) to source(24)),
            // Into what was cut off on either side.
            29 to (source(44) to source(29)),
            30 to (source(45) to source(30)),
            35 to (source(50) to source(50)),
            69 to (source(84) to source(84)),
            // There is nothing before the first picture and nothing after the last.
            74 to (0 to source(89)),
            75 to (0 to source(89)),
            76 to (source(1) to source(89)),
            80 to (source(5) to source(5)),
        )
        assertEquals(expected, expected.mapValues { (frame, _) -> film[frame].numbers() })
    }

    @Test
    fun everyTransitionWorksOnThisDevice() {
        val p = project(320, 180, FrameRate(30, 1))
        val track = p.apply(Command.AddTrack(Kind.Text))!!
        val looks = listOf(0xFFC02020 to 0xFFFFFFFF, 0xFF2040C0 to 0xFFFFFF00)
        val clips = (0..TransitionKind.entries.size).map { i ->
            val (box, letters) = looks[i % 2]
            val style = TextStyle("SALEP", size = 300, color = letters, background = box)
            // Five frames each, put one after the other.
            p.apply(Command.InsertText(style, track, p.rate.frameToSample(i * 5L)))!!.also {
                p.apply(Command.TrimEnd(it, p.rate.frameToSample((i + 1) * 5L)))
            }
        }
        // Each is half done on the cut, and over two frames later.
        TransitionKind.entries.forEachIndexed { i, kind -> p.apply(Command.SetTransition(clips[i + 1], Transition(kind, 3))) }
        val film = allFrames(p.export())
        assertEquals(clips.size * 5, film.size)
        TransitionKind.entries.forEachIndexed { i, kind ->
            val during = film[(i + 1) * 5]
            assertTrue("$kind leaves the first", during.differsFrom(film[i * 5 + 3]) > 0.02)
            assertTrue("$kind is not yet the second", during.differsFrom(film[(i + 1) * 5 + 2]) > 0.02)
        }
    }

    /** How much of the picture has another colour. */
    private fun Bitmap.differsFrom(other: Bitmap): Double {
        fun Bitmap.all() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }
        val (here, there) = all() to other.all()
        return here.indices.count { !near(here[it], there[it], 60) } / here.size.toDouble()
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
    fun soundThatIsCutOffInFrontStaysInItsPlace() {
        for (name in listOf("click.mp3", "click.flac")) {
            val p = project(320, 180, FrameRate(30, 1))
            val clip = p.put(name, 0)
            p.apply(Command.TrimStart(clip, p.rate.frameToSample(12)))
            // There has to be something to see as well.
            val text = p.apply(Command.InsertText(TextStyle("Salep"), null, 0))!!
            p.apply(Command.TrimEnd(text, p.rate.frameToSample(30)))
            val onset = loudness(p.export()).first { (_, level) -> level > 3_000 }.first
            assertEquals("the click in $name", 500_000, onset, 1_500)
        }
    }

    @Test
    fun detachedSoundStaysAndCanBeMoved() {
        val p = project(320, 180, FrameRate(30, 1))
        val video = p.put("counter.mp4", 0)
        val sound = p.apply(Command.DetachSound(video))!!
        fun onset() = loudness(p.export()).first { (_, level) -> level > 3_000 }.first
        assertEquals("where it was", 1_000_000, onset(), 1_500)
        p.apply(Command.MoveClip(sound, p.state.value.trackOf(sound)!!.id, 24_000))
        assertEquals("half a second later, and nothing left in the video", 1_500_000, onset(), 1_500)
    }

    @Test
    fun picturesAreRotatedCroppedAndMirrored() {
        val p = project(640, 360, FrameRate(24, 1))
        // Upright it is 300 × 400, green with yellow in the top right, so 270 × 360 on the canvas.
        val photo = p.put("photo.jpg", 0)
        fun picture() = frames(p.export(), listOf(3)).single()
        fun Bitmap.check(what: String, color: Int, x: Int, y: Int) {
            val seen = getPixel(320 + x, 180 + y)
            assertTrue("$what at $x, $y is ${Integer.toHexString(seen)}", near(color, seen))
        }
        val green = 0xFF008000.toInt()

        // A quarter clockwise: the top right comes to lie at the bottom right.
        p.apply(Command.SetPlacement(photo, Placement(rotation = 900), 0))
        picture().run {
            check("turned, bottom right", Color.YELLOW, 120, 70)
            check("turned, top right", green, 120, -70)
            check("turned, bottom left", green, -120, 70)
            check("turned, above", Color.BLACK, 0, -160)
        }
        p.apply(Command.SetPlacement(photo, Placement(), 0))

        p.apply(Command.SetMirror(photo, true))
        picture().run {
            check("mirrored, top left", Color.YELLOW, -70, -120)
            check("mirrored, top right", green, 70, -120)
        }
        p.apply(Command.SetMirror(photo, false))

        // Only the lower half is left, twice as wide as before in a canvas that has the room.
        p.apply(Command.SetCrop(photo, Crop(top = 500)))
        picture().run {
            check("cropped, top right", green, 200, -120)
            check("cropped, top left", green, -200, -120)
            check("cropped, beside", Color.BLACK, 300, 0)
        }
    }

    @Test
    fun layersAreTurnedPlacedAndStacked() {
        val p = project(640, 360, FrameRate(24, 1))
        // Red with blue in the top left, to be shown turned clockwise: blue moves to the top right.
        val video = p.put("turned.mp4", 0)
        // Green with yellow in the top left, taken with a turned camera: likewise.
        val photo = p.put("photo.jpg", 0)
        p.apply(Command.SetPlacement(video, Placement(250, 500, 1000), 0))
        p.apply(Command.SetPlacement(photo, Placement(750, 500, 1000), 0))
        val style = TextStyle("M", size = 200, color = 0xFFFFFFFF, background = 0xFF000000)
        val text = p.apply(Command.InsertText(style, null, 0))!!
        p.apply(Command.SetPlacement(text, Placement(500, 500, 1000), 0))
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
