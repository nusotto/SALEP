package app.salep.editor.data

import app.salep.editor.core.Command
import app.salep.editor.core.EditorSession
import app.salep.editor.core.FrameRate
import app.salep.editor.core.TextStyle
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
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
        assertEquals("Yeni 🎬", (first as ProjectSummary).name)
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
    fun `a damaged file is listed as one and stays as it is`() {
        val store = ProjectStore(folder.root)
        store.write("bad", "{ half a fi")
        store.write("other", "{\"notes\":[]}")
        store.write("good", project("İyi"))
        for ((i, id) in listOf("other", "bad", "good").withIndex()) File(folder.root, "$id.salep").setLastModified(1000L * (i + 1))
        val (good, bad, other) = store.list()
        assertEquals("İyi", (good as ProjectSummary).name)
        assertEquals(listOf(DamagedProject("bad"), DamagedProject("other")), listOf(bad, other))
        assertEquals("{ half a fi", store.read("bad"))
    }

    @Test
    fun `looking at the list while a project is written loses nothing`() {
        val store = ProjectStore(folder.root)
        store.write("a", project("0"))
        val done = AtomicBoolean()
        val looking = thread { while (!done.get()) store.list() }
        try {
            for (i in 1..200) {
                val text = project("$i")
                store.write("a", text)
                assertEquals(text, store.read("a"))
            }
        } finally {
            done.set(true)
            looking.join()
        }
    }

    @Test
    fun `another name changes nothing else, not even the order`() {
        val store = ProjectStore(folder.root)
        store.write("old", project("Eski"))
        store.write("new", project("Yeni"))
        File(folder.root, "old.salep").setLastModified(1000)
        store.rename("old", "Boğaz \"turu\" 🎬")
        assertEquals(project("Boğaz \"turu\" 🎬"), store.read("old"))
        assertEquals(listOf("new", "old"), store.list().map { it.id })
    }

    @Test
    fun `a copy is a project of its own`() {
        val store = ProjectStore(folder.root)
        store.write("a", project("Asıl"))
        val copy = store.copy("a", "Asıl (kopya)")
        store.delete("a")
        assertEquals(listOf(copy to "Asıl (kopya)"), store.list().map { it.id to (it as ProjectSummary).name })
        assertEquals(project("Asıl (kopya)"), store.read(copy))
        store.write("bad", "{ half a fi")
        assertThrows(IOException::class.java) { store.rename("bad", "x") }
        assertEquals("{ half a fi", store.read("bad"))
    }
}
