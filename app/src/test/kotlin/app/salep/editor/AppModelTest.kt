package app.salep.editor

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import app.salep.editor.core.Asset
import app.salep.editor.core.Command
import app.salep.editor.core.EditorSession
import app.salep.editor.core.FrameRate
import app.salep.editor.core.Kind
import app.salep.editor.data.ProjectStore
import app.salep.editor.ui.StillEngine
import app.salep.editor.ui.home.NewProject
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AppModelTest {
    private val app = RuntimeEnvironment.getApplication() as Application
    private val store = ProjectStore(File(app.filesDir, "projects"))
    private val held get() = app.contentResolver.persistedUriPermissions.map { it.uri.toString() }.toSet()

    private fun write(id: String, uri: String) {
        app.contentResolver.takePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        EditorSession.create(id, 640, 360, FrameRate(30, 1)).use { p ->
            val asset = p.apply(Command.AddAsset(Asset(kind = Kind.Audio, uri = uri, name = "a", durationUs = 1_000_000)))!!
            p.apply(Command.InsertMedia(asset, null, 0))
            store.write(id, p.save())
        }
    }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000
        while (!condition() && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    @Test
    fun `deleting a project lets go of the files only it used`() {
        write("holiday", "content://media/1")
        write("birthday", "content://media/2")
        val model = AppModel(app, SavedStateHandle())
        waitFor { model.projects?.size == 2 }
        assertEquals(setOf("content://media/1", "content://media/2"), held)
        model.delete(model.projects!!.first { it.id == "holiday" })
        waitFor { held.size == 1 }
        assertEquals(setOf("content://media/2"), held)
    }

    @Test
    fun `a project that cannot be saved is not made`() {
        // A plain file stands in for a disk without room.
        File(app.filesDir, "projects").writeText("")
        val model = AppModel(app, SavedStateHandle(), newEngine = { StillEngine() })
        model.creating = true
        model.create(NewProject("Yeni", 640, 360, FrameRate(30, 1)))
        assertEquals(R.string.save_failed, model.problem)
        assertTrue("what was chosen stays on the screen", model.creating)
        assertNull(model.editor)
    }

    @Test
    fun `files left behind earlier are let go at the start`() {
        write("holiday", "content://media/1")
        app.contentResolver
            .takePersistableUriPermission(Uri.parse("content://media/9"), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        AppModel(app, SavedStateHandle())
        waitFor { held.size == 1 }
        assertEquals(setOf("content://media/1"), held)
    }
}
