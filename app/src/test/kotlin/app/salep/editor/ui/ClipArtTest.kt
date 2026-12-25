package app.salep.editor.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import app.salep.editor.core.Asset
import app.salep.editor.core.ClipView
import app.salep.editor.core.Command
import app.salep.editor.core.FrameRate
import app.salep.editor.core.Kind
import app.salep.editor.core.Placement
import app.salep.editor.core.SAMPLE_RATE
import app.salep.editor.core.Sound
import app.salep.editor.freeSession
import app.salep.editor.media.MediaLibrary
import app.salep.editor.ui.editor.ClipArt
import app.salep.editor.ui.editor.EditorScreen
import app.salep.editor.ui.editor.EditorViewModel
import app.salep.editor.ui.editor.Wave
import app.salep.editor.ui.editor.momentNear
import app.salep.editor.ui.editor.strength
import app.salep.editor.ui.theme.SalepTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every still is orange, and every sound is half as loud as it can be. */
internal class Gallery(private val files: MediaLibrary = Shelf(), private val broken: Boolean = false) : MediaLibrary by files {
    val stills = mutableListOf<Long>()
    val sounds = mutableListOf<Long>()

    override suspend fun still(asset: Asset, us: Long, height: Int, exact: Boolean): Bitmap? {
        stills += us
        return if (broken) null else Bitmap.createBitmap(height * 16 / 9, height, Bitmap.Config.ARGB_8888).apply { eraseColor(ORANGE) }
    }

    override suspend fun loudness(asset: Asset, from: Long, steps: Int): ByteArray? {
        sounds += from
        return if (broken) null else ByteArray(steps) { 127 }
    }

    override suspend fun open(uri: Uri): Asset? = files.open(uri)

    companion object {
        const val ORANGE = 0xFFFF8800.toInt()
    }
}

/** Pictures and waves on the timeline: when they are fetched and where they are drawn. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "tr-w411dp-h891dp-xhdpi")
class ClipArtTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val film = Asset(1, Kind.Video, "film", "film", 60_000_000, 1920, 1080)
    private val song = Asset(2, Kind.Audio, "song", "song", 600_000_000)

    private fun TestScope.art(library: Gallery, busy: () -> Boolean = { false }) = ClipArt(library, this, busy)

    // --- Fetching ---

    @Test
    fun `what was asked for last is fetched first, and once`() = runTest {
        val library = Gallery()
        val art = art(library)
        for (us in listOf(0L, 1L, 2L, 1L)) assertNull(art.still(film, us, 100))
        advanceUntilIdle()
        assertEquals(listOf(1L, 2L, 0L), library.stills)
        for (us in 0L..2L) assertNotNull(art.still(film, us, 100))
        advanceUntilIdle()
        assertEquals(3, library.stills.size)
    }

    @Test
    fun `what a finger rushed past is not fetched`() = runTest {
        val library = Gallery()
        val art = art(library)
        for (us in 0L until 500) art.still(film, us, 100)
        advanceUntilIdle()
        assertTrue("${library.stills.size}", library.stills.size < 100)
        assertEquals(499L, library.stills.first())
    }

    @Test
    fun `nothing is fetched while the decoders are needed elsewhere`() = runTest {
        val library = Gallery()
        var busy = true
        val art = art(library) { busy }
        art.still(film, 0, 100)
        art.wave(song, 0)
        advanceUntilIdle()
        assertEquals(0, library.stills.size + library.sounds.size)
        busy = false
        art.still(film, 0, 100)
        art.wave(song, 0)
        advanceUntilIdle()
        assertEquals(listOf(0L) to listOf(0L), library.stills to library.sounds)
    }

    @Test
    fun `a file that cannot be read is not tried again and again`() = runTest {
        val library = Gallery(broken = true)
        val art = art(library)
        repeat(3) {
            assertNull(art.still(film, 0, 100))
            assertNull(art.wave(song, 0))
            advanceUntilIdle()
        }
        assertEquals(1 to 1, library.stills.size to library.sounds.size)
    }

    @Test
    fun `sound comes a minute at a time`() = runTest {
        val library = Gallery()
        val art = art(library)
        art.wave(song, 0)
        art.wave(song, 2)
        advanceUntilIdle()
        assertEquals(setOf(0L, 12_000L), library.sounds.toSet())
        assertEquals(127, art.wave(song, 2)!!.loudest(0, 10))
    }

    // --- Measuring ---

    @Test
    fun `a wave knows the loudest moment of any stretch`() {
        val steps = ByteArray(6000) { (it % 100).toByte() }.also { it[3210] = 200.toByte() }
        val wave = Wave(steps)
        assertEquals(5, wave.loudest(3, 6))
        assertEquals(200, wave.loudest(3210, 3211))
        assertEquals(200, wave.loudest(0, 6000))
        assertEquals("from the middle of the coarse ones on", 200, wave.loudest(3000, 3300))
        assertEquals(99, wave.loudest(4000, 6000))
        assertEquals("nothing beyond the end", 0, wave.loudest(6020, 7000))
        assertEquals("at least one", 5, wave.loudest(5, 5))
    }

    @Test
    fun `volume and fades shape the wave`() {
        val clip = ClipView(1, 0, 10_000, placement = Placement(), sound = Sound(volume = 500, fadeIn = 1_000, fadeOut = 2_000))
        assertEquals(0f, clip.strength(0), 0.01f)
        assertEquals(0.25f, clip.strength(500), 0.01f)
        assertEquals(0.5f, clip.strength(5_000), 0.01f)
        assertEquals(0.25f, clip.strength(9_000), 0.01f)
    }

    @Test
    fun `zooming asks for few different moments`() {
        assertEquals(4_000_000, momentNear(4_700_000, 1_100_000))
        assertEquals(4_500_000, momentNear(4_700_000, 700_000))
        assertEquals("close up they are an eighth of a second apart", 4_625_000, momentNear(4_700_000, 10))
        assertEquals(0, momentNear(0, 9_000_000))
    }

    // --- Drawing ---

    private val rate = FrameRate(30, 1)
    private val session = freeSession("Deneme", 1920, 1080, rate)

    private fun asset(kind: Kind, seconds: Int = 4) = session.apply(
        Command.AddAsset(Asset(kind = kind, uri = "$kind", name = "$kind", durationUs = seconds * 1_000_000L, width = 1920, height = 1080)),
    )!!

    private fun show(library: MediaLibrary): EditorViewModel {
        val vm = EditorViewModel(session, StillEngine(), library) {}
        compose.setContent { SalepTheme { EditorScreen(vm, onBack = {}) } }
        compose.waitForIdle()
        // Drawing for the first time tells what is needed, which then takes a moment to come.
        draw()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        compose.waitForIdle()
        return vm
    }

    private fun draw() = compose.runOnIdle {
        val window = compose.activity.window.decorView
        Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888).also { window.draw(Canvas(it)) }
    }

    /** How many pixels of a clip pass [test]. */
    private fun count(clip: Int, test: (Int) -> Boolean): Pair<Int, Int> {
        val box = compose.onNodeWithTag("clip $clip").fetchSemanticsNode().boundsInRoot
        val image = draw()
        val xs = box.left.toInt().coerceAtLeast(0) until box.right.toInt().coerceAtMost(image.width)
        val ys = box.top.toInt() until box.bottom.toInt()
        return xs.sumOf { x -> ys.count { y -> test(image.getPixel(x, y)) } } to xs.count() * ys.count()
    }

    @Test
    fun `clips of videos and pictures show what is in them`() {
        val film = session.apply(Command.InsertMedia(asset(Kind.Video), null, 0))!!
        val photo = session.apply(Command.InsertMedia(asset(Kind.Image), null, 0, over = true))!!
        val library = Gallery()
        show(library)
        for (clip in listOf(film, photo)) {
            val (orange, all) = count(clip) { it == Gallery.ORANGE }
            assertTrue("$orange of $all", orange > all / 2)
        }
        assertTrue("one is enough for a picture, several for a film: ${library.stills}", library.stills.size in 3..20)
    }

    @Test
    fun `sound shows as a wave`() {
        val clip = session.apply(Command.InsertMedia(asset(Kind.Audio), null, 0))!!
        val library = Gallery()
        val vm = show(library)
        assertEquals(listOf(0L), library.sounds)
        fun dark() = count(clip) { Color.red(it) < 130 && Color.alpha(it) == 255 }.first
        val loud = dark()
        assertTrue("$loud", loud > 500)
        compose.runOnIdle { vm.select(clip); vm.setSound(Sound(volume = 0)); vm.select(EditorViewModel.NONE) }
        compose.waitForIdle()
        assertTrue("silent now: ${dark()}", dark() < loud / 2)
    }

    @Test
    fun `without pictures a clip is as it was`() {
        val film = session.apply(Command.InsertMedia(asset(Kind.Video), null, 0))!!
        show(Gallery(broken = true))
        assertEquals(0, count(film) { it == Gallery.ORANGE }.first)
        compose.onNodeWithTag("clip $film").performClick()
        assertEquals(SAMPLE_RATE * 4, session.state.value.clip(film)!!.endSample)
    }
}
