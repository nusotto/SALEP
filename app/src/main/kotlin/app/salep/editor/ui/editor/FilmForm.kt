package app.salep.editor.ui.editor

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.salep.editor.R
import app.salep.editor.core.FrameRate
import app.salep.editor.core.ProjectView
import app.salep.editor.media.FilmSettings
import app.salep.editor.ui.edge
import app.salep.editor.ui.edgeLabel
import app.salep.editor.ui.edges
import app.salep.editor.ui.label
import app.salep.editor.ui.sizeAt
import app.salep.editor.ui.theme.Palette

/** What was picked for the film. What was not is as in the project, even once that changes. */
data class FilmChoice(val edge: Int? = null, val rate: FrameRate? = null, val quality: Int = FilmSettings.USUAL) {
    fun of(project: ProjectView): FilmSettings {
        val (width, height) = edge?.let(project::sizeAt) ?: (project.width to project.height)
        return FilmSettings(width, height, rate ?: project.rate, quality)
    }
}

private val qualities = listOf(500 to R.string.quality_low, FilmSettings.USUAL to R.string.quality_usual, 2000 to R.string.quality_high)

/** Asks what kind of film to make. */
@Composable
fun FilmDialog(project: ProjectView, choice: FilmChoice, onChange: (FilmChoice) -> Unit, onDismiss: () -> Unit, onStart: () -> Unit) =
    Dialog(onDismiss) { FilmForm(project, choice, onChange, onDismiss, onStart) }

@Composable
internal fun FilmForm(project: ProjectView, choice: FilmChoice, onChange: (FilmChoice) -> Unit, onDismiss: () -> Unit, onStart: () -> Unit) {
    val film = choice.of(project)
    Surface(shape = MaterialTheme.shapes.large, color = Palette.Ground) {
        Column(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 8.dp)) {
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(stringResource(R.string.export), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                Setting(R.string.resolution) {
                    Choices {
                        for (edge in (edges + project.edge).distinct().sorted()) {
                            if (project.sizeAt(edge) != null) {
                                Choice(edgeLabel(edge), minOf(film.width, film.height) == edge) { onChange(choice.copy(edge = edge)) }
                            }
                        }
                    }
                }
                Setting(R.string.frame_rate) {
                    Choices {
                        for (rate in (FrameRate.Presets + project.rate).distinct()) {
                            Choice(rate.label(), film.rate == rate) { onChange(choice.copy(rate = rate)) }
                        }
                    }
                }
                Setting(R.string.quality) {
                    Choices { for ((quality, name) in qualities) Choice(stringResource(name), film.quality == quality) { onChange(choice.copy(quality = quality)) } }
                }
                val size = Formatter.formatShortFileSize(LocalContext.current, film.bytes(project.rate.frameToSample(project.durationFrames)))
                Text(
                    stringResource(R.string.film_details, film.width, film.height, film.rate.label(), size),
                    Modifier.testTag("film size"), color = Palette.Dim, style = MaterialTheme.typography.bodyMedium,
                )
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onDismiss) { Text(stringResource(R.string.cancel)) }
                TextButton(onStart, Modifier.testTag("start export")) { Text(stringResource(R.string.export)) }
            }
        }
    }
}
