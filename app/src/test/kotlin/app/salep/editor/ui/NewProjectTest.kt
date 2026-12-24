package app.salep.editor.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.salep.editor.core.FrameRate
import app.salep.editor.ui.home.NewProject
import app.salep.editor.ui.home.NewProjectScreen
import app.salep.editor.ui.theme.SalepTheme
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "tr-w400dp-h860dp-xhdpi")
class NewProjectTest {
    @get:Rule val compose = createComposeRule()

    private var created: NewProject? = null

    private fun show() = compose.setContent {
        SalepTheme { NewProjectScreen(defaultName = "Proje 1", onBack = {}, onCreate = { created = it }) }
    }

    private fun pick(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()

    @Test
    fun `choices decide the canvas`() {
        show()
        compose.onNodeWithText("1920 × 1080").assertIsDisplayed()
        pick("aspect 9:16")
        pick("edge 720")
        pick("rate 30000/1001")
        compose.onNodeWithTag("aspect 9:16").assertIsSelected()
        compose.onNodeWithText("720 × 1280").assertIsDisplayed()
        compose.onNodeWithTag("create").performClick()
        assertEquals(NewProject("Proje 1", 720, 1280, FrameRate(30_000, 1001)), created)
    }

    @Test
    fun `a canvas no encoder takes cannot be created`() {
        show()
        pick("aspect 21:9")
        pick("edge 2160")
        compose.onNodeWithTag("create").assertIsNotEnabled()
    }

    @Test
    fun `rates read the way editors write them`() {
        val tr = Locale.forLanguageTag("tr")
        assertEquals("23,976", FrameRate(24_000, 1001).label(tr))
        assertEquals("29,97", FrameRate(30_000, 1001).label(tr))
        assertEquals("59.94", FrameRate(60_000, 1001).label(Locale.ENGLISH))
        assertEquals("25", FrameRate(25, 1).label(tr))
    }
}
