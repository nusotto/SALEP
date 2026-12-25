package app.salep.editor.ui

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import app.salep.editor.core.Asset
import app.salep.editor.core.Command
import app.salep.editor.core.Cycle
import app.salep.editor.core.CycleKind
import app.salep.editor.core.Kind
import app.salep.editor.core.Motion
import app.salep.editor.core.Move
import app.salep.editor.core.MoveKind
import app.salep.editor.core.TextStyle
import app.salep.editor.core.Transition
import app.salep.editor.core.TransitionKind
import app.salep.editor.media.Fonts
import app.salep.editor.ui.editor.Panel
import app.salep.editor.ui.editor.Part
import app.salep.editor.ui.editor.stickers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** How titles look, stickers, and how clips come, go and move about. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "tr-w411dp-h891dp-xhdpi")
class TitleTest : EditorBench() {
    private val shown = Glimpse()

    init {
        engine = shown
    }

    @Before fun fonts() = Fonts.open(ApplicationProvider.getApplicationContext())

    private fun title(frame: Long = 0, text: String = "Salep") = session.apply(Command.InsertText(TextStyle(text), null, at(frame)))!!

    private fun edit(clip: Int, panel: Panel) {
        compose.runOnIdle { vm.select(clip); vm.open(panel) }
        compose.waitForIdle()
    }

    private fun style(id: Int) = now(id).style!!

    /** Picks something from the row called [row], which may be out of sight. */
    private fun pick(row: String, name: String) {
        compose.onNodeWithTag(row).performScrollTo()
        if (row == "fonts" || row == "looks") compose.onNodeWithTag(row).performScrollToNode(hasContentDescription(name))
        compose.onNode(hasContentDescription(name) and hasAnyAncestor(hasTestTag(row))).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun tile(name: String) = compose.onNodeWithContentDescription(name)

    // --- Titles ---

    @Test
    fun `a font is picked by its name`() {
        val clip = title()
        show()
        edit(clip, Panel.Text)
        pick("fonts", "Lobster")
        assertEquals("lobster", style(clip).font)
        pick("fonts", "Press Start 2P")
        assertEquals("pressstart", style(clip).font)
        undo()
        assertEquals("one step each", "lobster", style(clip).font)
    }

    @Test
    fun `a look changes everything but the words, their size and place`() {
        val clip = title()
        show()
        edit(clip, Panel.Text)
        compose.runOnIdle { vm.setText(style(clip).copy(size = 120)) }
        pick("looks", "Afiş")
        val poster = style(clip)
        assertEquals("Salep" to 120, poster.text to poster.size)
        assertEquals("anton", poster.font)
        assertTrue(poster.outline > 0)
        pick("looks", "Düz")
        assertEquals(TextStyle("Salep", size = 120), style(clip))
        undo()
        assertEquals(poster, style(clip))
    }

    @Test
    fun `an outline has a colour and a width, and goes away again`() {
        val clip = title()
        show()
        edit(clip, Panel.Text)
        compose.onNodeWithContentDescription("Kontur kalınlığı").assertDoesNotExist()
        pick("outline", "Kırmızı")
        assertEquals(0xFFE2543E, style(clip).outlineColor)
        assertTrue(style(clip).outline > 0)
        slider("Kontur kalınlığı").slideTo(120f)
        assertEquals(120, style(clip).outline)
        pick("outline", "Mavi")
        assertEquals("it keeps its width", 120, style(clip).outline)
        pick("outline", "Kontur yok")
        assertEquals(0, style(clip).outline)
    }

    @Test
    fun `a shadow is switched on and off`() {
        val clip = title()
        show()
        edit(clip, Panel.Text)
        pick("shadow", "Siyah")
        assertNotEquals(0L, style(clip).shadow)
        pick("shadow", "Gölge yok")
        assertEquals(0L, style(clip).shadow)
    }

    @Test
    fun `other changes keep the font`() {
        val clip = session.apply(Command.InsertText(TextStyle("Salep", font = "caveat", outline = 40, outlineColor = 1, shadow = 2), null, 0))!!
        show()
        edit(clip, Panel.Text)
        compose.onNodeWithTag("text field").performTextReplacement("Tarçın")
        compose.waitForIdle()
        assertEquals(TextStyle("Tarçın", font = "caveat", outline = 40, outlineColor = 1, shadow = 2), style(clip))
    }

    // --- Stickers ---

    @Test
    fun `a sticker lands large at the playhead`() {
        insert(media(Kind.Video))
        show()
        compose.runOnIdle { vm.seek(12) }
        press("Çıkartma ekle")
        assertEquals(Panel.Stickers, vm.panel)
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("🎉"))
        compose.onAllNodesWithText("🎉")[0].performClick()
        compose.waitForIdle()
        assertNull(vm.panel)
        val clip = now(vm.selected)
        assertEquals("🎉", clip.style!!.text)
        assertTrue(clip.style!!.size >= 200)
        assertEquals(at(12), clip.startSample)
        undo()
        assertNull(view.clip(clip.id))
    }

    @Test
    fun `every sticker is there only once`() {
        val all = stickers.flatMap { it.second }
        assertEquals(all.size, all.toSet().size)
        assertTrue("${all.size}", all.size >= 100)
    }

    // --- Motion ---

    @Test
    fun `a picture comes and goes in its own way`() {
        val clip = insert(media(Kind.Video))
        show()
        clip(clip).performClick()
        press("Animasyon")
        tile("Yükselme").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(Motion(enter = Move(MoveKind.Rise, 15)), now(clip).motion)
        assertEquals("it is shown", listOf(0L), shown.played)
        choice("Çıkış").performClick()
        tile("Sağa").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(Motion(Move(MoveKind.Rise, 15), Move(MoveKind.SlideRight, 15)), now(clip).motion)
        assertEquals("near the end", listOf(0L, 30L), shown.played)
        choice("Giriş").performClick()
        tile("Yükselme").assertIsSelected()
        tile("Yok").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(Motion(leave = Move(MoveKind.SlideRight, 15)), now(clip).motion)
        undo()
        assertEquals(Move(MoveKind.Rise, 15), now(clip).motion.enter)
    }

    @Test
    fun `its length is kept with another kind, and is one step`() {
        val clip = insert(media(Kind.Video))
        show()
        edit(clip, Panel.Motion)
        tile("Belirme").performClick()
        slider("Animasyonun süresi").slideTo(20f)
        assertEquals(Move(MoveKind.Fade, 20), now(clip).motion.enter)
        compose.runOnIdle {
            for (len in listOf(24L, 30L)) vm.stretchMotion(Part.Enter, len)
            vm.finishMotion(Part.Enter)
        }
        assertEquals(Move(MoveKind.Fade, 30), now(clip).motion.enter)
        tile("Büyüme").performClick()
        compose.waitForIdle()
        assertEquals(Move(MoveKind.Grow, 30), now(clip).motion.enter)
        undo()
        undo()
        assertEquals(Move(MoveKind.Fade, 20), now(clip).motion.enter)
    }

    @Test
    fun `it moves about while it is there`() {
        val clip = title()
        show()
        edit(clip, Panel.Motion)
        choice("Döngü").performClick()
        tile("Sallanma").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(Cycle(CycleKind.Swing, 30), now(clip).motion.cycle)
        tile("Yok").performScrollTo().performClick()
        compose.waitForIdle()
        assertNull(now(clip).motion.cycle)
    }

    @Test
    fun `only titles are typed`() {
        val (film, title) = insert(media(Kind.Video)) to title()
        show()
        edit(film, Panel.Motion)
        tile("Daktilo").assertDoesNotExist()
        edit(title, Panel.Motion)
        tile("Daktilo").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(MoveKind.Type, now(title).motion.enter?.kind)
    }

    @Test
    fun `an end with a transition says that it comes first`() {
        val asset = media(Kind.Video)
        val first = insert(asset)
        val second = insert(asset, 60)
        session.apply(Command.SetTransition(second, Transition(TransitionKind.Crossfade, 10)))
        show()
        val why = "Bu uçta geçiş var. Animasyon yerine o görünür."
        edit(second, Panel.Motion)
        compose.onNode(hasText(why)).assertExists()
        choice("Çıkış").performClick()
        compose.onNode(hasText(why)).assertDoesNotExist()
        edit(first, Panel.Motion)
        compose.onNode(hasText(why)).assertExists()
    }

    @Test
    fun `sound does not move`() {
        val clip = insert(session.apply(Command.AddAsset(Asset(kind = Kind.Audio, uri = "a", name = "a", durationUs = 2_000_000, hasAudio = true)))!!)
        show()
        clip(clip).performClick()
        compose.onNodeWithContentDescription("Animasyon").assertDoesNotExist()
    }
}
