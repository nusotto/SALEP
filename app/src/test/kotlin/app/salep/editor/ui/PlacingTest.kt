package app.salep.editor.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import app.salep.editor.core.Command
import app.salep.editor.core.Crop
import app.salep.editor.core.Kind
import app.salep.editor.core.Placement
import app.salep.editor.core.TextStyle
import app.salep.editor.core.TrackFlag
import app.salep.editor.ui.editor.EditorViewModel
import app.salep.editor.ui.editor.Panel
import app.salep.editor.ui.editor.PreviewFrame
import app.salep.editor.ui.editor.Stage
import app.salep.editor.ui.theme.SalepTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Where pictures and titles lie, set by hand on the picture itself and by number in the panel. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "tr-w400dp-h860dp-xhdpi")
class PlacingTest : EditorBench() {
    private val preview get() = compose.onNodeWithTag("preview")

    private fun put(id: Int, placement: Placement) = session.apply(Command.SetPlacement(id, placement, 0))

    private fun placement(id: Int) = now(id).placement

    /** A place on the canvas, in thousandths, as the preview shows it. */
    private fun spot(x: Float, y: Float): Offset {
        val area = preview.fetchSemanticsNode().size
        return Stage(area.width.toFloat(), area.height.toFloat(), 1920, 1080).onScreen(Offset(1.92f * x, 1.08f * y))
    }

    /** From one place on the canvas to another, in the steps a finger would take. */
    private fun drag(from: Offset, to: Offset) {
        preview.performTouchInput {
            down(from)
            repeat(10) { moveTo(from + (to - from) * ((it + 1) / 10f)) }
            up()
        }
        compose.waitForIdle()
    }

    private fun two(): Pair<Int, Int> {
        val left = insert(media(Kind.Video))
        val right = insert(media(Kind.Image))
        put(left, Placement(x = 250, scale = 500))
        put(right, Placement(x = 750, scale = 500))
        return left to right
    }

    @Test
    fun `a tap on the picture selects what is there`() {
        val (left, right) = two()
        show()
        preview.performTouchInput { click(spot(250f, 500f)) }
        assertEquals(left, vm.selected)
        preview.performTouchInput { click(spot(750f, 500f)) }
        assertEquals(right, vm.selected)
        preview.performTouchInput { click(spot(500f, 100f)) }
        assertEquals(EditorViewModel.NONE, vm.selected)
        // Whatever lies on top comes first, and what is hidden not at all.
        put(right, Placement(x = 250, scale = 300))
        preview.performTouchInput { click(spot(250f, 500f)) }
        assertEquals(right, vm.selected)
        session.apply(Command.SetTrack(view.trackOf(right)!!.id, TrackFlag.Visible, false))
        preview.performTouchInput { click(spot(250f, 500f)) }
        assertEquals(left, vm.selected)
        compose.runOnIdle { vm.seek(60) }
        preview.performTouchInput { click(spot(250f, 500f)) }
        assertEquals("over by then", EditorViewModel.NONE, vm.selected)
    }

    @Test
    fun `a turned picture is found where it is`() {
        val id = insert(media(Kind.Video))
        put(id, Placement(scale = 500, rotation = 900))
        show()
        preview.performTouchInput { click(spot(500f, 100f)) }
        assertEquals(id, vm.selected)
        preview.performTouchInput { click(spot(300f, 500f)) }
        assertEquals(EditorViewModel.NONE, vm.selected)
    }

    @Test
    fun `another tap on a title opens it`() {
        val title = session.apply(Command.InsertText(TextStyle("Salep", size = 200), null, 0))!!
        show()
        preview.performTouchInput { click(spot(500f, 500f)) }
        assertEquals(title to null, vm.selected to vm.panel)
        compose.mainClock.advanceTimeBy(1_000)
        preview.performTouchInput { click(spot(500f, 500f)) }
        assertEquals(Panel.Text, vm.panel)
    }

    @Test
    fun `a finger moves the picture in one step`() {
        val (left, _) = two()
        show()
        drag(spot(250f, 500f), spot(350f, 700f))
        val there = placement(left)
        assertEquals("what the finger is on is selected", left, vm.selected)
        assertTrue("$there", there.x in 325..350 && there.y in 650..700 && there.scale == 500)
        undo()
        assertEquals(Placement(x = 250, scale = 500), placement(left))
    }

    @Test
    fun `a selected picture moves from anywhere`() {
        val (left, right) = two()
        show()
        compose.runOnIdle { vm.select(left) }
        drag(spot(750f, 500f), spot(750f, 800f))
        assertTrue(placement(left).y > 700)
        assertEquals(Placement(x = 750, scale = 500), placement(right))
    }

    @Test
    fun `the middle holds on to a picture that comes near`() {
        val id = insert(media(Kind.Video))
        put(id, Placement(x = 300, y = 300, scale = 500))
        show()
        compose.runOnIdle {
            assertTrue(vm.grab(576f, 324f))
            assertFalse(vm.place(0.1f, 0.1f))
            assertTrue("caught in the middle", vm.place(0.095f, 0.05f))
            assertEquals(500 to 450, placement(id).let { it.x to it.y })
            assertFalse("and still there", vm.place(0.002f, 0f))
            assertFalse(vm.place(0.02f, 0f))
            vm.letGo()
        }
        assertEquals("nothing of the way is lost", 517, placement(id).x)
    }

    @Test
    fun `two fingers zoom and turn, and right angles hold on`() {
        val id = insert(media(Kind.Video))
        put(id, Placement(x = 300, rotation = 20))
        show()
        compose.runOnIdle {
            assertTrue(vm.grab(960f, 540f))
            vm.place(0.01f, 0f)
            assertEquals("what is only moved stays as it was turned", 20, placement(id).rotation)
            assertFalse(vm.place(0f, 0f, zoom = 1.5f, turn = 30f))
            assertEquals(1500 to 320, placement(id).let { it.scale to it.rotation })
            assertTrue(vm.place(0f, 0f, turn = 55f))
            assertEquals(900, placement(id).rotation)
            vm.letGo()
        }
    }

    @Test
    fun `the corner makes it larger and turns it`() {
        val id = insert(media(Kind.Video))
        put(id, Placement(scale = 500))
        show()
        compose.runOnIdle { vm.select(id) }
        // From the lower right corner straight away from the middle.
        drag(spot(750f, 750f), spot(900f, 900f))
        assertEquals(800.0, placement(id).scale.toDouble(), 30.0)
        assertEquals(500 to 500, placement(id).let { it.x to it.y })
        assertEquals(0, placement(id).rotation)
    }

    @Test
    fun `nothing moves on a locked track`() {
        val id = insert(media(Kind.Video))
        session.apply(Command.SetTrack(view.trackOf(id)!!.id, TrackFlag.Locked, true))
        show()
        drag(spot(500f, 500f), spot(500f, 900f))
        assertEquals(Placement(), placement(id))
        compose.onNodeWithText("Bu kanal kilitli", substring = true).assertExists()
    }

    @Test
    fun `moving a clip with keys keeps where it was before`() {
        val id = insert(media(Kind.Video))
        show()
        compose.runOnIdle { vm.select(id) }
        press("Anahtar kare koy")
        assertEquals(listOf(0L), now(id).keys)
        compose.runOnIdle { vm.seek(30) }
        drag(spot(500f, 500f), spot(500f, 900f))
        assertEquals(listOf(0L, at(30)), now(id).keys)
        assertEquals(Placement(), session.placementAt(id, 0))
        assertTrue(session.placementAt(id, at(30))!!.y > 800)
        press("Anahtar kareyi kaldır")
        assertEquals(listOf(0L), now(id).keys)
        // It takes the playhead to be on the clip.
        compose.runOnIdle { vm.seek(60) }
        press("Anahtar kare koy")
        compose.onNodeWithText("oynatma çizgisini klibin içine getir", substring = true).assertExists()
    }

    @Test
    fun `the panel leads from key to key`() {
        val id = insert(media(Kind.Video))
        for (f in listOf(10L, 40L)) session.apply(Command.SetKey(id, at(f), true))
        show()
        compose.runOnIdle { vm.select(id) }
        press("Yerleşim")
        compose.onNodeWithContentDescription("Sonraki anahtar kare").performClick()
        assertEquals(10L, vm.playhead)
        compose.onNodeWithContentDescription("Sonraki anahtar kare").performClick()
        assertEquals(40L, vm.playhead)
        compose.onNodeWithContentDescription("Önceki anahtar kare").performClick()
        assertEquals(10L, vm.playhead)
    }

    @Test
    fun `the panel follows the key it changes`() {
        val id = insert(media(Kind.Video))
        session.apply(Command.SetKey(id, 0, true))
        show()
        compose.runOnIdle { vm.select(id) }
        press("Yerleşim")
        slider("Yatay konum").slideTo(200f)
        slider("Dikey konum").slideTo(-300f)
        assertEquals(Placement(700, 200), session.placementAt(id, 0))
    }

    @Test
    fun `the frame follows a picture with a key`() {
        val id = insert(media(Kind.Video))
        session.apply(Command.SetKey(id, 0, true))
        vm = EditorViewModel(session, engine, Shelf()) {}
        val tracks = Watched(view.tracks)
        compose.setContent { SalepTheme { PreviewFrame(vm, view.copy(tracks = tracks)) } }
        compose.runOnIdle { vm.select(id) }
        draw()
        tracks.looks = 0
        draw()
        assertEquals("all is as it was", 0, tracks.looks)
        compose.runOnIdle { vm.setPlacement(Placement(700, 200)) }
        draw()
        assertTrue("it has moved", tracks.looks > 0)
    }

    @Test
    fun `the playhead holds on to the keys of the selected clip`() {
        val id = insert(media(Kind.Video))
        session.apply(Command.SetKey(id, at(25), true))
        show()
        val near = { vm.timeline.x(at(26)).toFloat() }
        compose.runOnIdle { assertFalse(vm.goTo(near())) }
        compose.runOnIdle {
            vm.seek(0)
            vm.select(id)
            assertTrue(vm.goTo(near()))
        }
        assertEquals(25L, vm.playhead)
    }

    @Test
    fun `the panel sets every number`() {
        val id = insert(media(Kind.Video))
        show()
        compose.runOnIdle { vm.select(id) }
        press("Yerleşim")
        slider("Yatay konum").slideTo(200f)
        slider("Dikey konum").slideTo(-305f)
        slider("Boyut").slideTo(0.3f)
        slider("Açı").slideTo(-330f)
        slider("Opaklık").performScrollTo().slideTo(504f)
        assertEquals(Placement(700, 195, 2000, -330, 500), placement(id))
        slider("Açı").assert(hasStateDescription("−33°"))
        compose.onNodeWithContentDescription("Artır: Açı").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Azalt: Yatay konum").performScrollTo().performClick()
        assertEquals(Placement(699, 195, 2000, -320, 500), placement(id))
        undo()
        assertEquals("each is a step of its own", 700, placement(id).x)
        // Near the middle and near a right angle it holds on.
        slider("Yatay konum").performScrollTo().slideTo(7f)
        slider("Açı").performScrollTo().slideTo(885f)
        assertEquals(500 to 900, placement(id).let { it.x to it.rotation })
    }

    @Test
    fun `buttons fit, fill, turn, mirror and reset`() {
        val id = insert(media(Kind.Video))
        show()
        compose.runOnIdle { vm.select(id) }
        press("Yerleşim")
        fun tap(name: String) = compose.onNodeWithText(name).performScrollTo().performClick().also { compose.waitForIdle() }
        repeat(2) { tap("90° çevir") }
        assertEquals(1800, placement(id).rotation)
        tap("90° çevir")
        slider("Açı").assert(hasStateDescription("−90°"))
        // Lying down it is 1080 wide at most, and has to be 1920.
        tap("Sığdır")
        assertEquals(562, placement(id).scale)
        tap("Doldur")
        assertEquals(1778, placement(id).scale)
        choice("Ayna").assertIsNotSelected()
        tap("Ayna")
        choice("Ayna").assertIsSelected()
        assertTrue(now(id).mirror)
        tap("Sıfırla")
        assertEquals(Placement() to false, placement(id) to now(id).mirror)
        undo()
        assertEquals("all in one step", 1778 to true, placement(id).scale to now(id).mirror)
    }

    @Test
    fun `a crop is dragged on the picture and seen at once`() {
        val id = insert(media(Kind.Video))
        show()
        compose.runOnIdle { vm.select(id) }
        press("Kırp")
        val field = compose.onNodeWithTag("crop")
        field.performTouchInput {
            down(centerRight)
            repeat(4) { moveBy(Offset(-width / 16f, 0f)) }
        }
        assertEquals(250.0, now(id).crop.right.toDouble(), 15.0)
        field.performTouchInput { up() }
        choice("1:1").performClick()
        // A square in the middle of 1920 × 1080.
        assertEquals(Crop(left = 219, right = 219), now(id).crop)
        field.performTouchInput {
            down(center)
            repeat(4) { moveBy(Offset(width / 2f, 0f)) }
            up()
        }
        assertEquals(Crop(left = 438), now(id).crop)
        compose.onNodeWithText("Sıfırla").performClick()
        assertEquals(Crop(), now(id).crop)
    }

    @Test
    fun `titles have a place but no crop`() {
        val title = session.apply(Command.InsertText(TextStyle("a"), null, 0))!!
        val sound = insert(media(Kind.Audio))
        show()
        compose.runOnIdle { vm.select(title) }
        compose.onNodeWithContentDescription("Yerleşim").assertExists()
        compose.onNodeWithContentDescription("Kırp").assertDoesNotExist()
        compose.runOnIdle { vm.select(sound) }
        for (name in listOf("Yerleşim", "Kırp", "Anahtar kare koy")) compose.onNodeWithContentDescription(name).assertDoesNotExist()
        assertNull(vm.panel)
    }
}
