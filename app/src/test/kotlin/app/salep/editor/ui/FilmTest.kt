package app.salep.editor.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import app.salep.editor.core.Command
import app.salep.editor.core.Composition
import app.salep.editor.core.FrameRate
import app.salep.editor.core.Kind
import app.salep.editor.media.FilmSettings
import app.salep.editor.ui.editor.FilmChoice
import app.salep.editor.ui.editor.FilmForm
import app.salep.editor.ui.editor.Panel
import app.salep.editor.ui.theme.SalepTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The shape of the canvas, and what kind of film is made of it. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "tr-w411dp-h891dp-xhdpi")
class FilmTest : EditorBench() {
    private fun canvas(width: Int, height: Int) = session.apply(Command.UpdateComposition(Composition(width, height, rate)))

    // --- The canvas ---

    @Test
    fun `the canvas takes another shape and what is on it stays in its place`() {
        val clip = insert(media(Kind.Video))
        show()
        compose.runOnIdle { vm.select(-1) }
        press("Tuval")
        assertEquals(Panel.Canvas, vm.panel)
        compose.onNodeWithContentDescription("16:9").assertIsSelected()
        compose.onNodeWithContentDescription("9:16").performClick()
        compose.waitForIdle()
        assertEquals(1080 to 1920, view.width to view.height)
        assertEquals(rate, view.rate)
        assertEquals(500 to 500, now(clip).placement.run { x to y })
        compose.onNodeWithContentDescription("9:16").assertIsSelected()
        compose.onNodeWithContentDescription("9:16").performClick()
        undo()
        assertEquals("the same shape again is no step", 1920 to 1080, view.width to view.height)
        compose.runOnIdle { vm.closePanel() }
        assertNull(vm.panel)
    }

    @Test
    fun `shapes that would be too wide are left out`() {
        canvas(3840, 2160)
        show()
        press("Tuval")
        compose.onNodeWithContentDescription("4:3").assertExists()
        compose.onNodeWithContentDescription("21:9").assertDoesNotExist()
    }

    // --- The film ---

    private var film = FilmChoice()

    private fun form() {
        film = FilmChoice()
        val state = mutableStateOf(film)
        val project = view
        compose.setContent {
            SalepTheme { FilmForm(project, state.value, { state.value = it; film = it }, {}, {}) }
        }
    }

    private fun pick(text: String) {
        compose.onNode(hasText(text) and isSelectable()).performClick()
        compose.waitForIdle()
    }

    private fun size() = film.of(view).run { width to height }

    @Test
    fun `it is as the project unless something else is picked`() {
        insert(media(Kind.Video))
        form()
        assertEquals(FilmSettings(view), film.of(view))
        compose.onNode(hasText("1080p") and isSelectable()).assertIsSelected()
        compose.onNode(hasText("30") and isSelectable()).assertIsSelected()
        compose.onNode(hasText("Önerilen") and isSelectable()).assertIsSelected()
        pick("720p")
        pick("60")
        pick("Yüksek")
        assertEquals(FilmSettings(1280, 720, FrameRate(60, 1), quality = 2000), film.of(view))
        compose.onNode(hasText("1280 × 720", substring = true)).assertExists()
    }

    @Test
    fun `other sizes keep the shape`() {
        canvas(854, 480)
        form()
        assertEquals(854 to 480, size())
        pick("1080p")
        assertEquals("not a pixel more for having been rounded", 1920 to 1080, size())
        canvas(1080, 1350)
        assertEquals(1080 to 1350, size())
        film = FilmChoice(edge = 720)
        assertEquals(720 to 900, size())
    }

    @Test
    fun `sizes no encoder takes are not offered`() {
        canvas(2520, 1080)
        form()
        compose.onNode(hasText("1440p") and isSelectable()).assertExists()
        compose.onNode(hasText("4K") and isSelectable()).assertDoesNotExist()
        film = FilmChoice(edge = 2160)
        assertEquals("nor kept from another shape", 2520 to 1080, size())
    }

    @Test
    fun `the size of the file is told beforehand`() {
        insert(media(Kind.Video))
        form()
        fun told() = compose.onNodeWithTag("film size").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString()
        val usual = told()
        assertTrue(usual, "MB" in usual)
        pick("Düşük")
        assertNotEquals(usual, told())
    }
}
