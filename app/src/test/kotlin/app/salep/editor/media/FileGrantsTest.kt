package app.salep.editor.media

import android.content.Context
import android.net.Uri
import app.salep.editor.core.Asset
import app.salep.editor.core.Command
import app.salep.editor.core.EditorSession
import app.salep.editor.core.FrameRate
import app.salep.editor.core.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class FileGrantsTest {
    private val resolver = (RuntimeEnvironment.getApplication() as Context).contentResolver
    private val grants = FileGrants(resolver)
    private val held get() = resolver.persistedUriPermissions.map { it.uri.toString() }.toSet()

    private fun saved(vararg uris: String) = EditorSession.create("p", 640, 360, FrameRate(30, 1)).use { p ->
        for (uri in uris) {
            val asset = p.apply(Command.AddAsset(Asset(kind = Kind.Audio, uri = uri, name = "a", durationUs = 1_000_000)))!!
            p.apply(Command.InsertMedia(asset, null, 0))
        }
        p.save()
    }

    @Test
    fun `only files that no project uses are let go`() {
        val used = listOf("content://media/1", "content://docs/tree%3Aa%2Fşarkı \"1\".mp3")
        val unused = listOf("content://media/12", "content://media/3")
        (used + unused).forEach { grants.keep(Uri.parse(it)) }
        assertEquals((used + unused).toSet(), held)
        grants.release(grants.unused { listOf(saved(used[0]), saved(), saved(used[1], used[0])) })
        assertEquals(used.toSet(), held)
    }

    @Test
    fun `a file added while the projects are read is kept`() {
        grants.keep(Uri.parse("content://media/1"))
        val unused = grants.unused {
            grants.keep(Uri.parse("content://media/2"))
            emptyList()
        }
        assertEquals(listOf(Uri.parse("content://media/1")), unused)
    }

    @Test
    fun `it is full when the next file pushes out the oldest`() {
        repeat(511) { grants.keep(Uri.parse("content://media/$it")) }
        assertFalse(grants.full)
        grants.keep(Uri.parse("content://media/511"))
        assertTrue(grants.full)
    }
}
