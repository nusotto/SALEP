package app.salep.editor.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import app.salep.editor.core.FrameRate
import app.salep.editor.data.ProjectSummary
import app.salep.editor.ui.home.HomeScreen
import app.salep.editor.ui.theme.SalepTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "tr-w400dp-h860dp-xhdpi")
class HomeScreenTest {
    @get:Rule val compose = createComposeRule()

    /** With frames at the end, a minute looked like an hour. */
    @Test
    fun `how long a project is reads like the length of any video`() {
        val ntsc = FrameRate(30_000, 1001)
        val projects = listOf(
            ProjectSummary("a", "Dakika", 1920, 1080, ntsc, 1800),
            ProjectSummary("b", "Saat", 1920, 1080, FrameRate(25, 1), 25 * 3725 + 24),
            ProjectSummary("c", "Boş", 1920, 1080, ntsc, 0),
        )
        compose.setContent { SalepTheme { HomeScreen(projects, {}, {}, { _, _ -> }, {}, {}) } }
        compose.onNodeWithText("1920 × 1080, 29,97 fps, 01:00").assertIsDisplayed()
        compose.onNodeWithText("1920 × 1080, 25 fps, 1:02:05").assertIsDisplayed()
        compose.onNodeWithText("1920 × 1080, 29,97 fps, 00:00").assertIsDisplayed()
    }
}
