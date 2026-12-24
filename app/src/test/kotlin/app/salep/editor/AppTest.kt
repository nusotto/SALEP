package app.salep.editor

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import app.salep.editor.core.EditorSession
import app.salep.editor.core.FrameRate
import app.salep.editor.data.ProjectStore
import app.salep.editor.ui.StillEngine
import app.salep.editor.ui.home.NewProject
import app.salep.editor.ui.theme.SalepTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The screens together with real project files; only the preview is stood in for. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "tr-w400dp-h860dp-xhdpi")
class AppTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = RuntimeEnvironment.getApplication() as Application
    private val folder = File(app.filesDir, "projects")
    private val away = File(app.filesDir, "away")
    private lateinit var model: AppModel

    /** A plain file in place of the folder stands in for a disk without room. */
    private fun fill() {
        check(folder.renameTo(away))
        folder.writeText("")
    }

    private fun makeRoom() {
        check(folder.delete() && away.renameTo(folder))
    }

    private fun tracks() = ProjectStore(folder).readAll().single().let { saved ->
        EditorSession.load(saved).use { it.state.value.tracks.size }
    }

    private fun editUnsaved() {
        model = AppModel(app, SavedStateHandle(), newEngine = { StillEngine() })
        compose.setContent { SalepTheme { App(model) } }
        compose.runOnIdle { model.create(NewProject("Deneme", 640, 360, FrameRate(30, 1))) }
        fill()
        compose.onNodeWithContentDescription("Metin ekle").performClick()
        compose.onNodeWithContentDescription("Geri").performClick()
    }

    @Test
    fun `leaving with changes that cannot be saved asks first`() {
        editUnsaved()
        compose.onNodeWithText("Vazgeç").performClick()
        assertNotNull(model.editor)
        makeRoom()
        compose.onNodeWithContentDescription("Geri").performClick()
        compose.onNodeWithText("Yeni proje").assertIsDisplayed()
        assertEquals(1, tracks())
    }

    @Test
    fun `changes that cannot be saved can be given up`() {
        editUnsaved()
        compose.onNodeWithText("Kaydetmeden çık").performClick()
        compose.onNodeWithText("Yeni proje").assertIsDisplayed()
        assertNull(model.editor)
        makeRoom()
        assertEquals(0, tracks())
    }
}
