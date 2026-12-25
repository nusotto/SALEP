package app.salep.editor

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.SavedStateHandle
import app.salep.editor.core.EditorSession
import app.salep.editor.core.FrameRate
import app.salep.editor.data.ProjectStore
import app.salep.editor.data.ProjectSummary
import app.salep.editor.ui.StillEngine
import app.salep.editor.ui.home.NewProject
import app.salep.editor.ui.theme.SalepTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private fun home(vararg names: String) {
        model = AppModel(app, SavedStateHandle(), newEngine = { StillEngine() })
        compose.setContent { SalepTheme { App(model) } }
        for (name in names) compose.runOnIdle { model.create(NewProject(name, 640, 360, FrameRate(30, 1))); model.close() }
        compose.waitForIdle()
        settle { model.projects?.size == names.size }
    }

    /** Waits for files to be read, which happens on another thread. */
    private fun settle(done: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000
        while (!done()) {
            check(System.nanoTime() < end) { "It never came" }
            Thread.sleep(5)
            compose.waitForIdle()
        }
    }

    private fun choose(project: String, what: String) {
        compose.onNodeWithContentDescription("$project: seçenekler").performClick()
        compose.onNodeWithText(what).performClick()
        compose.waitForIdle()
    }

    private fun names() = ProjectStore(folder).list().map { (it as ProjectSummary).name }.toSet()

    @Test
    fun `a project gets another name`() {
        home("Deneme", "Öteki")
        choose("Deneme", "Yeniden adlandır")
        compose.onNodeWithTag("new name").performTextReplacement("  ")
        compose.onNodeWithText("Kaydet").assertIsNotEnabled()
        compose.onNodeWithTag("new name").performTextReplacement("Boğaz turu ")
        compose.onNodeWithText("Kaydet").performClick()
        compose.waitForIdle()
        assertEquals(setOf("Boğaz turu", "Öteki"), names())
        settle { model.projects!!.any { (it as ProjectSummary).name == "Boğaz turu" } }
    }

    @Test
    fun `a project is copied`() {
        home("Deneme")
        choose("Deneme", "Kopyala")
        assertEquals(setOf("Deneme", "Deneme (kopya)"), names())
    }

    @Test
    fun `a project is deleted once that is sure`() {
        home("Deneme")
        choose("Deneme", "Sil")
        assertEquals(setOf("Deneme"), names())
        compose.onNodeWithText("Sil").performClick()
        compose.waitForIdle()
        assertEquals(emptySet<String>(), names())
    }

    @Test
    fun `a damaged project says so and stays until it is deleted`() {
        folder.mkdirs()
        val file = File(folder, "bad.salep").apply { writeText("{ half a fi") }
        model = AppModel(app, SavedStateHandle(), newEngine = { StillEngine() })
        compose.setContent { SalepTheme { App(model) } }
        settle { model.projects != null }

        compose.onNodeWithText("Okunamayan proje").assertIsDisplayed().performClick()
        compose.onNodeWithText("Bu proje dosyası bozuk, açılamıyor.").assertIsDisplayed()
        compose.onNodeWithText("Bitti").performClick()
        assertNull(model.editor)

        // There is no name to change and nothing to copy.
        compose.onNodeWithContentDescription("Okunamayan proje: seçenekler").performClick()
        compose.onNodeWithText("Yeniden adlandır").assertDoesNotExist()
        compose.onNodeWithText("Kopyala").assertDoesNotExist()
        compose.onNodeWithText("Sil").performClick()
        assertEquals("{ half a fi", file.readText())
        compose.onNodeWithText("Sil").performClick()
        compose.waitForIdle()
        assertFalse(file.exists())
        settle { model.projects!!.isEmpty() }
    }

    @Test
    fun `a disk without room keeps the old name and says so`() {
        home("Deneme")
        fill()
        choose("Deneme", "Kopyala")
        assertNotNull(model.problem)
        makeRoom()
        assertEquals(setOf("Deneme"), names())
    }
}
