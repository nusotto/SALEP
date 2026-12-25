package app.salep.editor

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.salep.editor.media.ExportState
import app.salep.editor.media.Exporter
import app.salep.editor.ui.editor.EditorScreen
import app.salep.editor.ui.editor.EditorViewModel
import app.salep.editor.ui.editor.ExportDialog
import app.salep.editor.ui.editor.FilmDialog
import app.salep.editor.ui.home.HomeScreen
import app.salep.editor.ui.home.NewProjectScreen
import app.salep.editor.ui.theme.Palette
import app.salep.editor.ui.theme.SalepTheme

class MainActivity : ComponentActivity() {
    private val model by viewModels<AppModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(bars, bars)
        setContent { SalepTheme { App(model) } }
    }
}

@Composable
internal fun App(model: AppModel) {
    val editor = model.editor
    val projects = model.projects
    when {
        editor != null -> {
            Editor(editor, model::close)
            DisposableEffect(editor) { onDispose(model::release) }
            if (model.leaving) LeaveDialog(onStay = { model.leaving = false }, onLeave = model::leave)
        }
        model.creating -> {
            BackHandler { model.creating = false }
            val number = projects.orEmpty().size + 1
            NewProjectScreen(stringResource(R.string.project_name, number), { model.creating = false }, model::create)
        }
        projects != null -> HomeScreen(projects, { model.creating = true }, { model.edit(it.id) }, model::rename, model::copy, model::delete)
    }
    model.problem?.let { problem ->
        AlertDialog(
            onDismissRequest = { model.problem = null },
            confirmButton = { TextButton({ model.problem = null }) { Text(stringResource(R.string.done)) } },
            text = { Text(stringResource(problem)) },
        )
    }
}

@Composable
private fun LeaveDialog(onStay: () -> Unit, onLeave: () -> Unit) {
    AlertDialog(
        onDismissRequest = onStay,
        text = { Text(stringResource(R.string.leave_unsaved_body)) },
        confirmButton = { TextButton(onLeave) { Text(stringResource(R.string.leave_unsaved), color = Palette.Warning) } },
        dismissButton = { TextButton(onStay) { Text(stringResource(R.string.cancel)) } },
        containerColor = Palette.Raised,
        shape = MaterialTheme.shapes.large,
    )
}

@Composable
private fun Editor(editor: EditorViewModel, onClose: () -> Unit) {
    val context = LocalContext.current
    val export by Exporter.state.collectAsStateWithLifecycle()
    val project by editor.state.collectAsStateWithLifecycle()
    var choosing by rememberSaveable { mutableStateOf(false) }
    fun start() = editor.export { project, json -> Exporter.start(context.applicationContext, project, json, editor.film.of(project)) }
    // The export runs either way; the permission only decides whether its notification shows.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { start() }

    BackHandler(onBack = onClose)
    EditorScreen(editor, onClose, onExport = { choosing = true })
    if (choosing) {
        FilmDialog(project, editor.film, { editor.film = it }, onDismiss = { choosing = false }) {
            choosing = false
            if (context.maySendNotifications()) start() else ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    LaunchedEffect(export is ExportState.Running) { editor.rest(export is ExportState.Running) }
    ExportDialog(
        export,
        onCancel = Exporter::cancel,
        onDismiss = Exporter::dismiss,
        onOpen = { context.offer(Intent(Intent.ACTION_VIEW).setDataAndType(it.video, "video/mp4")) },
        onShare = { context.offer(Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, it.video)) },
    )
}

private fun Context.maySendNotifications() = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

/** Passes a finished film on to another app. */
private fun Context.offer(intent: Intent) {
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        startActivity(Intent.createChooser(intent, null))
    } catch (_: ActivityNotFoundException) {
        // The chooser says so itself.
    }
}
