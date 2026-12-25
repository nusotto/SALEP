package app.salep.editor

import android.Manifest
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.salep.editor.media.ExportState
import app.salep.editor.media.Exporter
import java.util.UUID
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** From an empty start to a film in the gallery, by hand. */
@RunWith(AndroidJUnit4::class)
class WholeWayTest {
    /** The default would redraw on whichever thread news comes from; the app itself never does. */
    @get:Rule val compose = createAndroidComposeRule<MainActivity>(StandardTestDispatcher())

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    @Before
    fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    @Test
    fun aTitleBecomesAFilm() {
        val name = "Deneme ${UUID.randomUUID().toString().take(8)}"
        val wait = 60_000L
        compose.waitUntil(wait) { compose.onAllNodesWithText(text(R.string.new_project)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text(R.string.new_project)).performClick()
        compose.onNodeWithText(text(R.string.name)).performScrollTo().performTextReplacement(name)
        compose.onNodeWithTag("edge 480").performScrollTo().performClick()
        compose.onNodeWithTag("create").performClick()

        compose.onNodeWithContentDescription(text(R.string.add_text)).performClick()
        compose.onNodeWithTag("text field").performTextReplacement("Salep")
        compose.onNodeWithText(text(R.string.done)).performClick()
        compose.onNodeWithTag("export").performClick()
        compose.onNodeWithTag("start export").performClick()
        compose.waitUntil(5 * wait) { Exporter.state.value.let { it is ExportState.Done || it is ExportState.Failed } }

        val film = (Exporter.state.value as ExportState.Done).video
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.export_done)).assertExists()
        MediaMetadataRetriever().run {
            setDataSource(context, film)
            assertEquals("90", extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT))
            assertEquals("854", extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH))
            release()
        }
        compose.onNodeWithText(text(R.string.done)).performClick()

        // Back on the list, the project is there and opens again.
        compose.onNodeWithContentDescription(text(R.string.back)).performClick()
        compose.waitUntil(wait) { compose.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(name).performClick()
        compose.waitUntil(wait) { compose.onAllNodes(hasTestTag("timecode")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Salep", useUnmergedTree = true).assertExists()
        context.contentResolver.delete(film, null, null)
    }
}
