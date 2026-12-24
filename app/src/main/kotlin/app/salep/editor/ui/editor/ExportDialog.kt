package app.salep.editor.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.salep.editor.R
import app.salep.editor.media.ExportState
import app.salep.editor.ui.theme.Palette
import app.salep.editor.ui.theme.Timecode

/** Follows an export from the first frame to the finished file. */
@Composable
fun ExportDialog(
    state: ExportState,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    onOpen: (ExportState.Done) -> Unit,
    onShare: (ExportState.Done) -> Unit,
) {
    if (state == ExportState.Idle) return
    val running = state is ExportState.Running
    Dialog(
        onDismissRequest = { if (!running) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = !running, dismissOnClickOutside = !running),
    ) {
        Surface(shape = MaterialTheme.shapes.large, color = Palette.Raised) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                when (state) {
                    is ExportState.Running -> {
                        Text(stringResource(R.string.export_running), style = MaterialTheme.typography.titleMedium)
                        LinearProgressIndicator(
                            progress = { state.done.toFloat() / state.total.coerceAtLeast(1) },
                            modifier = Modifier.fillMaxWidth(),
                            trackColor = Palette.Line,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(R.string.export_frames, state.done, state.total),
                                Modifier.weight(1f), color = Palette.Dim, style = Timecode,
                            )
                            TextButton(onCancel) { Text(stringResource(R.string.cancel)) }
                        }
                    }
                    is ExportState.Done -> {
                        Text(stringResource(R.string.export_done), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.export_place), color = Palette.Dim)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onDismiss) { Text(stringResource(R.string.done)) }
                            TextButton({ onShare(state) }) { Text(stringResource(R.string.share)) }
                            TextButton({ onOpen(state) }) { Text(stringResource(R.string.watch)) }
                        }
                    }
                    is ExportState.Failed -> {
                        Text(stringResource(R.string.export_not_done), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(state.reason), color = Palette.Dim)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onDismiss) { Text(stringResource(R.string.done)) }
                        }
                    }
                    ExportState.Idle -> Unit
                }
            }
        }
    }
}
