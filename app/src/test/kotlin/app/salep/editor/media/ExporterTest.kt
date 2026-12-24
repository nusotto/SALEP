package app.salep.editor.media

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import app.salep.editor.R
import app.salep.editor.core.EditorSession
import app.salep.editor.core.FrameRate
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ExporterTest {
    @Test
    fun `an export that may not start says so`() {
        // The system refuses when the app has just left the screen.
        val refusing = object : ContextWrapper(RuntimeEnvironment.getApplication() as Context) {
            override fun startForegroundService(service: Intent): ComponentName = throw IllegalStateException("not now")
        }
        val project = EditorSession.create("p", 640, 360, FrameRate(30, 1))
        Exporter.start(refusing, project.state.value, project.save())
        assertEquals(ExportState.Failed(R.string.export_stopped), Exporter.state.value)
        Exporter.dismiss()
        assertEquals(ExportState.Idle, Exporter.state.value)
    }

    @Test
    fun `file names keep what a file name can hold`() {
        assertEquals("Boğaz turu", fileName("Boğaz turu"))
        assertEquals("a_b_c_ 1_2", fileName("a/b\\c: 1?2"))
        assertEquals("SALEP", fileName(" .. "))
        assertEquals("SALEP", fileName(""))
        assertEquals(80, fileName("x".repeat(300)).length)
    }
}
