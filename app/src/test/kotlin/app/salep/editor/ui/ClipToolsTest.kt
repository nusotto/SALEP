package app.salep.editor.ui

import android.net.Uri
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.salep.editor.core.Command
import app.salep.editor.core.EditorSession
import app.salep.editor.core.FrameRate
import app.salep.editor.core.Kind
import app.salep.editor.core.Sound
import app.salep.editor.core.TextStyle
import app.salep.editor.core.TrackFlag
import app.salep.editor.ui.editor.Panel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the strip below the timeline does to the selected clip. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "tr-w400dp-h860dp-xhdpi")
class ClipToolsTest : EditorBench() {
    private fun select(id: Int) = compose.runOnIdle { vm.select(id) }

    private fun offered(name: String) = compose.onAllNodes(hasContentDescription(name)).fetchSemanticsNodes().isNotEmpty()

    private fun length(id: Int) = rate.sampleToFrame(now(id).endSample) - rate.sampleToFrame(now(id).startSample)

    @Test
    fun `a preset changes the speed and the length`() {
        val id = insert(media(Kind.Video))
        show()
        select(id)
        press("Hız")
        choice("1×").assertIsSelected()
        choice("2×").performClick().assertIsSelected()
        assertEquals(2000 to 30L, now(id).speed to length(id))
        compose.onNodeWithTag("clip length").assert(hasText("00:01:00"))
        compose.onNodeWithText("Bitti").performClick()
        compose.onNodeWithText("2× · Video.bin", useUnmergedTree = true).assertExists()
        undo()
        assertEquals(1000 to 60L, now(id).speed to length(id))
    }

    @Test
    fun `the slider reaches from a tenth to tenfold and holds on to normal`() {
        val id = insert(media(Kind.Video))
        show()
        select(id)
        press("Hız")
        for ((place, speed) in listOf(-1f to 100, 1f to 10_000, 0.01f to 1000, 0.3f to 2000, -0.301f to 500)) {
            slider("Klibin hızı").slideTo(place)
            assertEquals("at $place", speed, now(id).speed)
        }
    }

    @Test
    fun `volume and fades are set while listening`() {
        val id = insert(media(Kind.Audio))
        show()
        select(id)
        press("Ses düzeyi")
        slider("Ses düzeyi").slideTo(1504f)
        assertEquals(Sound(volume = 1500), now(id).sound)
        compose.onNodeWithText("%150").assertIsDisplayed()
        slider("Açılma süresi").slideTo(0.52f)
        slider("Kısılma süresi").slideTo(1f)
        assertEquals(Sound(1500, 24_000, 48_000), now(id).sound)
        compose.onNodeWithText("0,5 s").assertIsDisplayed()
        undo()
        assertEquals("each slider is a step of its own", Sound(1500, 24_000, 0), now(id).sound)
        slider("Ses düzeyi").slideTo(1012f)
        assertEquals("as loud as the file is easy to hit", 1000, now(id).sound.volume)
    }

    @Test
    fun `a copy follows its clip`() {
        val id = insert(media(Kind.Video))
        show()
        select(id)
        press("Çoğalt")
        val copy = view.tracks.single().clips.last()
        assertEquals(at(60) to at(120), copy.startSample to copy.endSample)
        assertEquals("the copy is what comes next", copy.id, vm.selected)
    }

    @Test
    fun `the frame at the playhead can be held`() {
        val id = insert(media(Kind.Video))
        show()
        select(id)
        compose.runOnIdle { vm.seek(20) }
        press("Dondur")
        assertEquals(listOf(0L, 20L, 110L), view.tracks.single().clips.map { rate.sampleToFrame(it.startSample) })
        assertEquals(0, now(vm.selected).speed)
        compose.onNodeWithText("Donuk · Video.bin", useUnmergedTree = true).assertExists()
        for (name in listOf("Hız", "Ses düzeyi", "Sesi ayır", "Dondur")) assertTrue(name, !offered(name))
    }

    @Test
    fun `the sound of a video gets a track of its own`() {
        val id = insert(media(Kind.Video, sound = true))
        show()
        select(id)
        press("Sesi ayır")
        assertEquals(0, now(id).sound.volume)
        assertEquals(Kind.Audio, view.trackOf(vm.selected)!!.kind)
        assertEquals(now(id).startSample, now(vm.selected).startSample)
        select(id)
        assertTrue("there is nothing left to detach", !offered("Sesi ayır"))
        assertTrue("but it can be turned up again", offered("Ses düzeyi"))
    }

    @Test
    fun `only what fits the clip is offered`() {
        val silent = insert(media(Kind.Video))
        val picture = insert(media(Kind.Image), frame = 60)
        val sound = insert(media(Kind.Audio))
        val title = session.apply(Command.InsertText(TextStyle("a"), null, 0))!!
        show()
        val tools = listOf("Metni düzenle", "Böl", "Klibi sil", "Hız", "Ses düzeyi", "Çoğalt", "Dondur", "Sesi ayır")
        fun tools(id: Int): List<String> {
            select(id)
            compose.waitForIdle()
            return tools.filter(::offered)
        }
        assertEquals(listOf("Böl", "Klibi sil", "Hız", "Çoğalt", "Dondur"), tools(silent))
        assertEquals(listOf("Böl", "Klibi sil", "Çoğalt"), tools(picture))
        assertEquals(listOf("Böl", "Klibi sil", "Hız", "Ses düzeyi", "Çoğalt"), tools(sound))
        assertEquals(listOf("Metni düzenle", "Böl", "Klibi sil", "Çoğalt"), tools(title))
    }

    @Test
    fun `a panel closes with its clip`() {
        val id = insert(media(Kind.Video))
        val title = session.apply(Command.InsertText(TextStyle("a"), null, 0))!!
        show()
        select(id)
        press("Hız")
        assertEquals(Panel.Speed, vm.panel)
        select(title)
        assertNull("a title has no speed", vm.panel)
        select(id)
        press("Hız")
        compose.runOnIdle { vm.deleteSelected() }
        assertNull(vm.panel)
        compose.onNodeWithTag("ruler").assertIsDisplayed()
    }

    @Test
    fun `a locked clip opens no panel`() {
        val id = insert(media(Kind.Video))
        session.apply(Command.SetTrack(view.trackOf(id)!!.id, TrackFlag.Locked, true))
        show()
        select(id)
        press("Hız")
        assertNull(vm.panel)
        compose.onNodeWithText("Bu kanal kilitli", substring = true).assertIsDisplayed()
    }
}

/** The timeline while the magnet is on, as in every new project. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "tr-w400dp-h860dp-xhdpi")
class MagnetScreenTest : EditorBench(EditorSession.create("Deneme", 1920, 1080, FrameRate(30, 1))) {
    @Test
    fun `the main track closes up and has nothing to nudge`() {
        val asset = media(Kind.Video)
        val clips = List(3) { insert(asset, it * 60L) }
        show()
        compose.runOnIdle { vm.select(clips[1]) }
        compose.onNodeWithContentDescription("Bir kare ileri").assertDoesNotExist()
        press("Klibi sil")
        assertEquals(at(60), now(clips[2]).startSample)
        compose.onNodeWithContentDescription("V1 kanalının seçenekleri, ana kanal").assertIsDisplayed()
    }

    @Test
    fun `the switch lets go of the main track and says so`() {
        val asset = media(Kind.Video)
        val clips = List(3) { insert(asset, it * 60L) }
        show()
        compose.onNodeWithTag("magnet").assertIsOn().performClick().assertIsOff()
        compose.onNodeWithText("Mıknatıs kapalı", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("V1 kanalının seçenekleri").assertIsDisplayed()
        compose.runOnIdle { vm.select(clips[1]) }
        press("Klibi sil")
        assertEquals(at(120), now(clips[2]).startSample)
        compose.onNodeWithTag("magnet").performClick()
        compose.onNodeWithText("Mıknatıs açık", substring = true).assertIsDisplayed()
        assertEquals(at(60), now(clips[2]).startSample)
    }

    @Test
    fun `a layer goes above the main track`() {
        val main = insert(media(Kind.Video))
        show(Shelf(kind = Kind.Image))
        compose.onNodeWithContentDescription("Üst katmana video veya görsel ekle").assertExists()
        compose.runOnIdle {
            vm.seek(10)
            vm.addMedia(listOf(Uri.parse("content://media/1")), over = true)
        }
        compose.waitForIdle()
        val over = vm.selected
        assertEquals(listOf(main, over), view.tracks.map { it.clips.single().id })
        assertEquals(at(10), now(over).startSample)
        assertEquals(0L, now(main).startSample)
    }
}
