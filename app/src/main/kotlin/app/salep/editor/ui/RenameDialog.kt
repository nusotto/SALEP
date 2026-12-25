package app.salep.editor.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.salep.editor.R
import app.salep.editor.ui.theme.Palette

/** Asks for another name. Only where one can do [without] may it be blank. */
@Composable
fun RenameDialog(name: String, without: Boolean = false, onDismiss: () -> Unit, onRename: (String) -> Unit) {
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
        confirmButton = { TextButton({ onRename(typed.trim()) }, enabled = without || typed.isNotBlank()) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
        containerColor = Palette.Raised,
        shape = MaterialTheme.shapes.large,
        // Of a width of its own. Robolectric never comes to rest with a text field in the usual one.
        properties = DialogProperties(usePlatformDefaultWidth = false),
    )
}
