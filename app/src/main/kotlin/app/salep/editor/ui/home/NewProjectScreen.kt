package app.salep.editor.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.salep.editor.R
import app.salep.editor.core.FrameRate
import app.salep.editor.core.canvasSize
import app.salep.editor.ui.label
import app.salep.editor.ui.theme.Icons
import app.salep.editor.ui.theme.Palette

data class NewProject(val name: String, val width: Int, val height: Int, val rate: FrameRate)

private val aspects = listOf(16 to 9, 9 to 16, 1 to 1, 4 to 5, 4 to 3, 21 to 9)
private val edges = listOf(480, 720, 1080, 1440, 2160)
private const val MAX_EDGE = 4096

@Composable
fun NewProjectScreen(defaultName: String, onBack: () -> Unit, onCreate: (NewProject) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var aspect by rememberSaveable { mutableIntStateOf(0) }
    var edge by rememberSaveable { mutableIntStateOf(1080) }
    var rateIndex by rememberSaveable { mutableIntStateOf(FrameRate.Presets.indexOf(FrameRate(30, 1))) }
    val rate = FrameRate.Presets[rateIndex]
    val (width, height) = remember(aspect, edge) { canvasSize(edge, aspects[aspect].first, aspects[aspect].second) }
    val fits = maxOf(width, height) <= MAX_EDGE

    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack) { Icon(Icons.Back, stringResource(R.string.back)) }
            Text(stringResource(R.string.new_project), style = MaterialTheme.typography.titleMedium)
        }
        Column(
            Modifier.weight(1f).widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            CanvasPreview(width, height, rate)
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.name)) },
                placeholder = { Text(defaultName) },
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
            )
            Choice(stringResource(R.string.aspect)) {
                aspects.forEachIndexed { i, (w, h) ->
                    Option(selected = aspect == i, tag = "aspect $w:$h", onClick = { aspect = i }) {
                        Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                            Box(Modifier.aspectRatio(w / h.toFloat(), matchHeightConstraintsFirst = h > w).border(1.5.dp, LocalContentColor.current))
                        }
                        Text("$w:$h", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            Choice(stringResource(R.string.resolution)) {
                edges.forEach {
                    Option(selected = edge == it, tag = "edge $it", onClick = { edge = it }) {
                        Text(if (it == 2160) "4K" else "${it}p", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            if (!fits) Text(stringResource(R.string.canvas_too_big), color = Palette.Warning)
            Choice(stringResource(R.string.frame_rate)) {
                FrameRate.Presets.forEachIndexed { i, it ->
                    Option(selected = rateIndex == i, tag = "rate ${it.num}/${it.den}", onClick = { rateIndex = i }) {
                        Text(it.label(), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
        Button(
            onClick = { onCreate(NewProject(name.trim().ifEmpty { defaultName }, width, height, rate)) },
            enabled = fits,
            modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth().padding(20.dp).heightIn(min = 52.dp).testTag("create"),
            shape = MaterialTheme.shapes.medium,
        ) { Text(stringResource(R.string.create_project)) }
    }
}

/** The empty canvas itself, in proportion, before it exists. */
@Composable
private fun CanvasPreview(width: Int, height: Int, rate: FrameRate) {
    Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier.aspectRatio(width / height.toFloat(), matchHeightConstraintsFirst = height > width)
                .background(Palette.Well).border(1.dp, Palette.Line),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("$width × $height", style = MaterialTheme.typography.titleMedium, softWrap = false)
                Text(
                    stringResource(R.string.canvas_rate, rate.label()),
                    color = Palette.Dim,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Choice(title: String, options: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.semantics { heading() }, color = Palette.Dim, style = MaterialTheme.typography.labelLarge)
        FlowRow(
            Modifier.selectableGroup().semantics { contentDescription = title },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) { options() }
    }
}

@Composable
private fun Option(selected: Boolean, tag: String, onClick: () -> Unit, content: @Composable () -> Unit) {
    val shape = MaterialTheme.shapes.medium
    CompositionLocalProvider(LocalContentColor provides if (selected) Palette.OnClip else Palette.Ink) {
        Row(
            Modifier.testTag(tag).clip(shape)
                .background(if (selected) Palette.Ink else Palette.Raised)
                .selectable(selected, role = Role.RadioButton, onClick = onClick)
                .heightIn(min = 48.dp).padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) { content() }
    }
}
