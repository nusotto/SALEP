package app.salep.editor

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.salep.editor.core.Command
import app.salep.editor.core.EditorSession
import app.salep.editor.core.FrameRate
import app.salep.editor.core.Placement
import app.salep.editor.core.TextStyle
import app.salep.editor.media.NativeEngine
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Watches the preview through a surface of its own. */
@RunWith(AndroidJUnit4::class)
class PreviewTest {
    private val thread = HandlerThread("pictures").apply { start() }
    private val picture = AtomicReference<Bitmap?>()
    private val numbers = CopyOnWriteArrayList<Int>()
    private val screen = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 3).apply {
        setOnImageAvailableListener({ reader ->
            reader.acquireLatestImage()?.use { image ->
                val plane = image.planes[0]
                val bitmap = Bitmap.createBitmap(plane.rowStride / 4, HEIGHT, Bitmap.Config.ARGB_8888)
                bitmap.copyPixelsFromBuffer(plane.buffer)
                val shown = Bitmap.createBitmap(bitmap, 0, 0, WIDTH, HEIGHT)
                numbers += shown.number()
                picture.set(shown)
            }
        }, Handler(thread.looper))
    }
    private lateinit var engine: NativeEngine

    private fun <T> main(body: () -> T): T {
        var result: Result<T>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(body) }
        return result!!.getOrThrow()
    }

    private fun show(session: EditorSession) = main {
        engine = NativeEngine(context)
        engine.setProject(session)
        engine.setSurface(screen.surface, WIDTH, HEIGHT)
    }

    private fun waitFor(what: String, seconds: Int = 30, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + seconds * 1000
        while (!condition()) {
            assertTrue("$what; last number ${picture.get()?.number()}", SystemClock.elapsedRealtime() < end)
            Thread.sleep(20)
        }
    }

    @After
    fun release() {
        main { engine.release() }
        // The last picture may still be looked at.
        thread.quitSafely()
        thread.join()
        screen.close()
    }

    @Test
    fun seekingShowsTheExactFrame() {
        val p = project(320, 180, FrameRate(30, 1))
        p.put("counter.mp4", 0)
        show(p)
        for (frame in listOf(40L, 41, 42, 12, 89, 0)) {
            main { engine.seek(frame) }
            waitFor("frame $frame shows picture ${frame * 25 / 30}") { picture.get()?.number() == (frame * 25 / 30).toInt() }
        }
        // Two seeks in a row: only the last one counts.
        main { engine.seek(70); engine.seek(20) }
        waitFor("the last seek wins") { picture.get()?.number() == 16 }
        assertEquals(20L, main { engine.frame })
    }

    /** Leads a finger through [places] faster than anything can be decoded, and then to [frame]. */
    private fun scrub(places: List<Long>, frame: Long, number: Int) {
        for (place in places) {
            main { engine.seek(place) }
            Thread.sleep(8)
        }
        main { engine.seek(frame) }
        waitFor("frame $frame shows picture $number") { picture.get()?.number() == number }
        // Nothing that was left on the way comes after it.
        Thread.sleep(200)
        assertEquals("frame $frame", number, picture.get()?.number())
    }

    @Test
    fun aFastFingerEndsOnTheExactFrame() {
        val p = project(320, 180, FrameRate(30, 1))
        p.put("counter.mp4", 0)
        show(p)
        val finger = Random(1)
        for (frame in listOf(88L, 3, 61, 47, 12)) {
            scrub(List(40) { finger.nextLong(90) }, frame, (frame * 25 / 30).toInt())
        }
    }

    /** There are more files than decoders, and it does not stay long enough to open any of them. */
    @Test
    fun aFastFingerCrossesManyFiles() {
        val p = project(320, 180, FrameRate(25, 1))
        repeat(8) { p.put("counter.mp4", 80L * it, copy = "counter$it.mp4") }
        show(p)
        val finger = Random(2)
        for ((file, number) in listOf(7 to 40, 0 to 12, 3 to 74, 4 to 0)) {
            scrub(List(40) { 80 * finger.nextLong(8) + finger.nextLong(75) }, 80L * file + number, number)
        }
    }

    /** As when the phone is locked while the finger is still on the timeline. */
    @Test
    fun theScreenMayGoWhileTheEngineIsBusy() {
        val p = project(320, 180, FrameRate(25, 1))
        p.put("counter.mp4", 0)
        show(p)
        for (frame in listOf(70L, 5, 62, 13, 41)) {
            main {
                engine.seek(frame)
                engine.setSurface(null, 0, 0)
                engine.setSurface(screen.surface, WIDTH, HEIGHT)
            }
        }
        waitFor("the last place") { picture.get()?.number() == 41 }
        // The project is closed on the way to the next one.
        main { engine.seek(74) }
    }

    @Test
    fun playingKeepsTime() {
        // A title costs nothing to decode, so this measures the clock and not the device.
        val p = project(320, 180, FrameRate(30, 1))
        p.apply(Command.InsertText(TextStyle("Salep"), null, 0))
        show(p)
        playAndCompare(3L..75)
    }

    /**
     * The speaker is the clock, so if it has to wait for a sound the picture waits as well. There is no screen here:
     * drawing takes an emulator so long that the sounds would have no time left.
     */
    @Test
    fun aSoundThatSetsInDoesNotHoldThePicture() {
        val p = project(320, 180, FrameRate(30, 1))
        val title = p.apply(Command.InsertText(TextStyle("Salep"), null, 0))!!
        p.apply(Command.TrimEnd(title, p.rate.frameToSample(300)))
        // Each from a file of its own, and so short that it is the opening that takes long.
        for (frame in listOf(75L, 135, 195, 255)) {
            val sound = p.put("click.mp3", frame, copy = "click$frame.mp3")
            p.apply(Command.TrimEnd(sound, p.rate.frameToSample(frame + 3)))
        }
        main {
            engine = NativeEngine(context)
            engine.setProject(p)
        }
        playAndCompare(30L..285)
    }

    /**
     * The priorities of the threads the engine may have started, by thread. The lower, the sooner it is their turn.
     * A thread that calls into Java goes by a number from then on.
     */
    private fun priorities(): Map<Int, Int> = File("/proc/self/task").listFiles().orEmpty().mapNotNull { task ->
        // Any of them may be gone by now.
        runCatching {
            val (id, name) = task.name.toInt() to File(task, "comm").readText().trim()
            if (Regex("salep-.*|Thread-.*").matches(name)) id to Process.getThreadPriority(id) else null
        }.getOrNull()
    }.toMap()

    @Test
    fun soundGoesBeforeThePictureAndThePictureBeforeTheRest() {
        val p = project(320, 180, FrameRate(25, 1))
        for (i in 0..3) p.put("counter.mp4", 100L * i, copy = "counter$i.mp4")
        val others = priorities().keys
        show(p)
        val seen = mutableMapOf<Int, Int>()
        // Files are opened and closed by threads that come and go. Only the one that draws stays.
        val lasting = (0..3).map { i ->
            main { engine.seek(100L * i + 10) }
            waitFor("clip $i") {
                seen += priorities() - others
                picture.getAndSet(null)?.number() == 10
            }
            (priorities() - others).keys
        }.reduce(Set<Int>::intersect)
        assertEquals("the picture", listOf(Process.THREAD_PRIORITY_DISPLAY), lasting.map(seen::get))
        assertEquals("files", setOf(Process.THREAD_PRIORITY_DEFAULT), (seen - lasting).values.toSet())
        main { engine.play() }
        waitFor("the sound") { Process.THREAD_PRIORITY_AUDIO in (priorities() - others - seen.keys).values }
    }

    /** Plays through these frames, at 30 a second, and compares their time with that of the system. */
    private fun playAndCompare(frames: LongRange) {
        main { engine.play() }
        waitFor("running") { main { engine.frame } >= frames.first }
        val (from, since) = main { engine.frame } to SystemClock.elapsedRealtime()
        waitFor("nearly done") { main { engine.frame } >= frames.last }
        val (to, now) = main { engine.frame } to SystemClock.elapsedRealtime()
        val seconds = (to - from) / 30.0
        assertTrue("$seconds s of film took ${now - since} ms", (now - since) / 1000.0 in seconds - 0.25..seconds + 0.25)
    }

    @Test
    fun playingPassesACutAndStopsAtTheEnd() {
        val p = project(320, 180, FrameRate(30, 1))
        val clip = p.put("counter.mp4", 0)
        p.apply(Command.Split(clip, p.rate.frameToSample(50)))
        show(p)
        main { engine.seek(30) }
        waitFor("ready") { picture.get()?.number() == 25 }
        main { engine.play() }
        waitFor("running") { main { engine.frame } > 32 }
        waitFor("past the cut") { main { engine.frame } >= 70 }
        waitFor("the end") { !main { engine.playing } }
        assertEquals(90L, main { engine.frame })
        waitFor("the last picture stays") { picture.get()?.number() == 74 }
    }

    /** Goes to every place in [film], a list of the number at each frame, and then plays all of it. */
    private fun showAndPlay(p: EditorSession, film: List<Int>, places: List<Int>) {
        show(p)
        for (frame in places + 0) {
            main { engine.seek(frame.toLong()) }
            waitFor("frame $frame shows picture ${film[frame]}") { picture.get()?.number() == film[frame] }
        }
        numbers.clear()
        main { engine.play() }
        waitFor("the end", seconds = 60) { !main { engine.playing } }
        assertEquals(film.size.toLong(), main { engine.frame })
        waitFor("the last picture stays") { picture.get()?.number() == film.last() }
        // Not all of them if the device is slow, but none that was cut out and none from before a cut.
        assertEquals(numbers.sortedBy { film.indexOf(it) }, numbers.toList())
        assertTrue("$numbers", film.containsAll(numbers))
    }

    @Test
    fun jumpCutsShowTheRightPictures() {
        val p = project(320, 180, FrameRate(25, 1))
        var clip = p.put("counter.mp4", 0)
        val track = p.state.value.trackOf(clip)!!.id
        for (cut in listOf(12L, 24, 36)) {
            val rest = p.apply(Command.Split(clip, p.rate.frameToSample(cut)))!!
            p.apply(Command.TrimStart(rest, p.rate.frameToSample(cut + 10)))
            p.apply(Command.MoveClip(rest, track, p.rate.frameToSample(cut)))
            clip = rest
        }
        showAndPlay(p, List(45) { it + 10 * (it / 12) }, places = listOf(36, 35, 24, 23, 12, 11, 44))
    }

    /** More files than there are decoders. */
    @Test
    fun manyFilesInASecondAllAppear() {
        val p = project(320, 180, FrameRate(25, 1))
        var track: Int? = null
        repeat(8) { file ->
            val start = 100L * file + 9 * file
            val clip = p.put("counter.mp4", 100L * file, copy = "counter$file.mp4")
            p.apply(Command.TrimStart(clip, p.rate.frameToSample(start)))
            p.apply(Command.TrimEnd(clip, p.rate.frameToSample(start + 5)))
            track = track ?: p.state.value.trackOf(clip)!!.id
            p.apply(Command.MoveClip(clip, track, p.rate.frameToSample(5L * file)))
        }
        showAndPlay(p, List(40) { it + 4 * (it / 5) }, places = List(8) { 5 * it })
    }

    @Test
    fun aTransitionShowsBothClips() {
        val p = project(320, 180, FrameRate(30, 1))
        p.passes(20)
        show(p)
        for ((frame, numbers) in listOf(30L to (37 to 25), 29L to (36 to 24), 75L to (0 to 74), 10L to (8 to 8), 45L to (50 to 50))) {
            main { engine.seek(frame) }
            waitFor("frame $frame shows $numbers") { picture.get()?.numbers() == numbers }
        }
        main { engine.seek(5) }
        waitFor("ready") { picture.get()?.number() == 4 }
        main { engine.play() }
        // The later clip is ahead by what was cut out, which is twelve pictures and more.
        waitFor("both while playing") { picture.get()?.numbers()?.let { (new, old) -> new in 25..45 && old in 10..32 && new > old + 8 } == true }
        waitFor("past the transition") { main { engine.frame } > 45 }
        assertTrue(main { engine.playing })
    }

    /** Large titles are drawn finer, up to what a texture can hold. */
    @Test
    fun enlargingATitleKeepsItsLines() {
        val p = project(1920, 1080, FrameRate(30, 1))
        val style = TextStyle("Bir fincan sıcak salep ve bir akşam", background = 0xFF0000FF)
        val title = p.apply(Command.InsertText(style, null, 0))!!
        fun boxHeight(): Int = picture.get()?.let { shown ->
            val rows = (0 until HEIGHT).filter { near(Color.BLUE, shown.getPixel(WIDTH / 2, it)) }
            if (rows.isEmpty()) 0 else rows.last() - rows.first() + 1
        } ?: 0
        show(p)
        waitFor("a title") { boxHeight() > 0 }
        val plain = boxHeight()
        for (scale in listOf(2000, 2500)) {
            p.apply(Command.SetPlacement(title, Placement(500, 500, scale), 0))
            main { engine.setProject(p) }
            val expected = plain * scale / 1000
            waitFor("$plain rows become $expected") { boxHeight() in expected - 4..expected + 4 }
        }
    }

    @Test
    fun playingAgainFromTheEndIsNoStop() {
        val p = project(320, 180, FrameRate(60, 1))
        p.apply(Command.InsertText(TextStyle("Salep"), null, 0))
        show(p)
        repeat(3) { round ->
            main { engine.seek(180) }
            waitFor("at the end") { main { engine.frame } == 180L }
            Thread.sleep(200)
            // The screen stops following as soon as it hears that playing is over.
            main {
                engine.seek(0)
                engine.play()
                val end = SystemClock.elapsedRealtime() + 30_000
                var last = 0L
                while (last < 30) {
                    assertTrue("round $round: stopped at $last", engine.playing)
                    val frame = engine.frame
                    assertTrue("round $round: from $last to $frame", frame in last..last + 60)
                    assertTrue("round $round: stuck at $frame", SystemClock.elapsedRealtime() < end)
                    last = frame
                    Thread.sleep(1)
                }
            }
        }
    }

    @Test
    fun pausingHoldsThePicture() {
        val p = project(320, 180, FrameRate(30, 1))
        p.put("counter.mp4", 0)
        show(p)
        main { engine.play() }
        waitFor("running") { main { engine.frame } > 5 }
        main { engine.pause() }
        waitFor("stopped") { !main { engine.playing } }
        val frame = main { engine.frame }
        Thread.sleep(300)
        assertEquals(frame, main { engine.frame })
        assertFalse(main { engine.playing })
        waitFor("the picture matches the playhead") { picture.get()?.number() == (frame * 25 / 30).toInt() }
    }

    @Test
    fun aSilentFilmLeavesOtherSoundAlone() {
        val lost = AtomicBoolean()
        val manager = context.getSystemService(AudioManager::class.java)
        // Stands in for a music player.
        val music = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setOnAudioFocusChangeListener({ if (it < 0) lost.set(true) }, Handler(Looper.getMainLooper())).build()
        assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, manager.requestAudioFocus(music))
        try {
            val p = project(320, 180, FrameRate(30, 1))
            val title = p.apply(Command.InsertText(TextStyle("Salep"), null, 0))!!
            // Long enough to add sound while it plays.
            p.apply(Command.TrimEnd(title, p.rate.frameToSample(1800)))
            show(p)
            main { engine.play() }
            waitFor("running") { main { engine.frame } > 5 }
            Thread.sleep(500)
            assertFalse("the music goes on", lost.get())
            // Sound that joins in while playing takes over after all.
            p.put("click.flac", 0)
            main { engine.setProject(p) }
            waitFor("the music stops") { lost.get() }
            // An edit right after pausing leaves the music alone, even while the engine is still stopping.
            main {
                manager.requestAudioFocus(music)
                lost.set(false)
                engine.pause()
                engine.setProject(p)
            }
            Thread.sleep(500)
            assertFalse("the music goes on after an edit", lost.get())
        } finally {
            manager.abandonAudioFocusRequest(music)
        }
    }

    private companion object {
        const val WIDTH = 320
        const val HEIGHT = 180
    }
}
