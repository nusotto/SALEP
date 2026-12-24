package app.salep.editor.media

import android.content.Context
import android.content.Intent
import app.salep.editor.R
import app.salep.editor.core.EditorSession
import app.salep.editor.core.FrameRate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class ExportServiceTest {
    @After fun forget() = Exporter.dismiss()

    @Test
    fun `an export that the system no longer allows today says so`() {
        val project = EditorSession.create("p", 640, 360, FrameRate(30, 1))
        Exporter.start(RuntimeEnvironment.getApplication() as Context, project.state.value, project.save())
        assertTrue(Exporter.state.value is ExportState.Running)
        val service = Robolectric.buildService(ExportService::class.java, Intent()).create()
        shadowOf(service.get()).setThrowInStartForeground(IllegalStateException("Time limit already exhausted"))
        service.startCommand(0, 1)
        assertEquals(ExportState.Failed(R.string.export_stopped), Exporter.state.value)
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
    }
}
