package app.salep.editor.data

import app.salep.editor.core.Command
import app.salep.editor.core.EditorSession
import app.salep.editor.core.FrameRate
import app.salep.editor.core.TextStyle
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProjectStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private fun project(name: String) =
        EditorSession.create(name, 1080, 1920, FrameRate(30_000, 1001)).use {
            it.apply(Command.InsertText(TextStyle("a"), null, 0))
            it.save()
        }

    @Test
    fun `projects are listed newest first with what a list needs`() {
        val store = ProjectStore(folder.root)
        assertTrue(store.list().isEmpty())
        store.write("old", project("Eski"))
        store.write("new", project("Yeni 🎬"))
        File(folder.root, "old.salep").setLastModified(1000)
        val (first, second) = store.list()
        assertEquals("Yeni 🎬", first.name)
        assertEquals(ProjectSummary("old", "Eski", 1080, 1920, FrameRate(30_000, 1001), 90), second)
        assertEquals(project("Eski"), store.read("old"))
        store.delete("new")
        assertEquals(listOf("old"), store.list().map { it.id })
    }

    @Test
    fun `reading them all never mistakes trouble for no projects`() {
        val store = ProjectStore(File(folder.root, "projects"))
        assertEquals(emptyList<String>(), store.readAll())
        store.write("a", project("A"))
        store.write("b", "{ from a newer version")
        assertEquals(setOf(project("A"), "{ from a newer version"), store.readAll().toSet())
        // A folder that cannot be listed, which a plain file stands in for.
        assertThrows(IOException::class.java) { ProjectStore(folder.newFile()).readAll() }
    }

    @Test
    fun `a damaged file neither shows up nor disappears`() {
        val store = ProjectStore(folder.root)
        store.write("good", project("İyi"))
        store.write("bad", "{ half a fi")
        assertEquals(listOf("good"), store.list().map { it.id })
        assertEquals("{ half a fi", store.read("bad"))
    }
}
