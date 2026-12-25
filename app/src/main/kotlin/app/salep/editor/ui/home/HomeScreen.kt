package app.salep.editor.ui.home

import android.text.format.DateUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.salep.editor.R
import app.salep.editor.core.SAMPLE_RATE
import app.salep.editor.data.DamagedProject
import app.salep.editor.data.ProjectEntry
import app.salep.editor.data.ProjectSummary
import app.salep.editor.ui.label
import app.salep.editor.ui.theme.Icons
import app.salep.editor.ui.theme.Palette

@Composable
fun HomeScreen(
    projects: List<ProjectEntry>,
    onNew: () -> Unit,
    onOpen: (ProjectEntry) -> Unit,
    onRename: (ProjectSummary, String) -> Unit,
    onCopy: (ProjectSummary) -> Unit,
    onDelete: (ProjectEntry) -> Unit,
) {
    var renaming by remember { mutableStateOf<ProjectSummary?>(null) }
    var deleting by remember { mutableStateOf<ProjectEntry?>(null) }
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.home_title),
            Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 12.dp),
            style = MaterialTheme.typography.headlineSmall,
        )
        if (projects.isEmpty()) {
            Box(Modifier.weight(1f).widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 20.dp)) {
                Text(stringResource(R.string.home_empty), color = Palette.Dim, style = MaterialTheme.typography.bodyLarge)
            }
        } else {
            LazyColumn(Modifier.weight(1f).widthIn(max = 640.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                items(projects, key = { it.id }) { project ->
                    when (project) {
                        is ProjectSummary -> ProjectRow(
                            project, onOpen = { onOpen(project) },
                            onRename = { renaming = project }, onCopy = { onCopy(project) }, onDelete = { deleting = project },
                        )
                        is DamagedProject -> DamagedRow(onOpen = { onOpen(project) }, onDelete = { deleting = project })
                    }
                    HorizontalDivider(Modifier.padding(start = 92.dp), color = Palette.Line)
                }
            }
        }
        Button(
            onNew,
            Modifier.widthIn(max = 600.dp).fillMaxWidth().padding(20.dp).heightIn(min = 52.dp).testTag("new project"),
            shape = MaterialTheme.shapes.medium,
        ) { Text(stringResource(R.string.new_project)) }
    }
    renaming?.let { project ->
        RenameDialog(project.name, onDismiss = { renaming = null }) { onRename(project, it); renaming = null }
    }
    deleting?.let { project ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = {
                val name = if (project is ProjectSummary) project.name else stringResource(R.string.project_damaged)
                Text(stringResource(R.string.delete_project, name))
            },
            text = { Text(stringResource(R.string.delete_project_body)) },
            confirmButton = {
                TextButton({ onDelete(project); deleting = null }) {
                    Text(stringResource(R.string.delete), color = Palette.Warning)
                }
            },
            dismissButton = { TextButton({ deleting = null }) { Text(stringResource(R.string.cancel)) } },
            containerColor = Palette.Raised,
            shape = MaterialTheme.shapes.large,
        )
    }
}

@Composable
private fun RenameDialog(name: String, onDismiss: () -> Unit, onRename: (String) -> Unit) {
    var typed by rememberSaveable { mutableStateOf(name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.padding(horizontal = 24.dp),
        title = { Text(stringResource(R.string.rename)) },
        text = {
            OutlinedTextField(
                typed, { typed = it }, Modifier.fillMaxWidth().testTag("new name"),
                label = { Text(stringResource(R.string.name)) }, singleLine = true, shape = MaterialTheme.shapes.medium,
            )
        },
        confirmButton = { TextButton({ onRename(typed.trim()) }, enabled = typed.isNotBlank()) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
        containerColor = Palette.Raised,
        shape = MaterialTheme.shapes.large,
        // Of a width of its own. Robolectric never comes to rest with a text field in the usual one.
        properties = DialogProperties(usePlatformDefaultWidth = false),
    )
}

@Composable
private fun ProjectRow(project: ProjectSummary, onOpen: () -> Unit, onRename: () -> Unit, onCopy: () -> Unit, onDelete: () -> Unit) {
    // Without the frames, which next to minutes and seconds look like seconds themselves.
    val length = DateUtils.formatElapsedTime(project.rate.frameToSample(project.durationFrames) / SAMPLE_RATE)
    EntryRow(
        project.name,
        stringResource(R.string.project_details, project.width, project.height, project.rate.label(), length),
        Palette.Dim, onOpen,
        listOf(R.string.rename to onRename, R.string.copy to onCopy, R.string.delete to onDelete),
    ) { CanvasShape(project.width, project.height, Modifier.fillMaxSize()) }
}

/** In the place of a project that cannot be read, which would otherwise be gone without a word. */
@Composable
private fun DamagedRow(onOpen: () -> Unit, onDelete: () -> Unit) = EntryRow(
    stringResource(R.string.project_damaged), stringResource(R.string.project_damaged_details),
    Palette.Warning, onOpen, listOf(R.string.delete to onDelete),
) { Icon(Icons.Damaged, null, Modifier.size(28.dp), tint = Palette.Warning) }

@Composable
private fun EntryRow(
    name: String, details: String, detailsColor: Color, onOpen: () -> Unit, actions: List<Pair<Int, () -> Unit>>,
    picture: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(56.dp, 44.dp), contentAlignment = Alignment.Center) { picture() }
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(details, color = detailsColor, style = MaterialTheme.typography.bodyMedium)
        }
        Box {
            var open by remember { mutableStateOf(false) }
            IconButton({ open = true }) { Icon(Icons.More, stringResource(R.string.project_menu, name), tint = Palette.Dim) }
            DropdownMenu(open, onDismissRequest = { open = false }, containerColor = Palette.Raised) {
                for ((text, action) in actions) {
                    DropdownMenuItem(text = { Text(stringResource(text)) }, onClick = { open = false; action() })
                }
            }
        }
    }
}

/** The outline of a canvas in its true proportions. */
@Composable
fun CanvasShape(width: Int, height: Int, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val scale = minOf(size.width / width, size.height / height)
        val shape = Size(width * scale, height * scale)
        val corner = Offset((size.width - shape.width) / 2, (size.height - shape.height) / 2)
        drawRect(Palette.Well, corner, shape)
        drawRect(Palette.Dim, corner, shape, style = Stroke(1.5.dp.toPx()))
    }
}
