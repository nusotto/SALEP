package app.salep.editor.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle as FontStyleSpec
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.salep.editor.R
import app.salep.editor.core.Align
import app.salep.editor.core.ClipView
import app.salep.editor.core.ProjectView
import app.salep.editor.core.TextStyle
import app.salep.editor.ui.theme.Palette
import app.salep.editor.ui.theme.Timecode
import kotlin.math.roundToInt

private val textColors = listOf(
    0xFFFFFFFF to R.string.color_white,
    0xFF000000 to R.string.color_black,
    0xFFF6D34B to R.string.color_yellow,
    0xFFE2543E to R.string.color_red,
    0xFF63B36A to R.string.color_green,
    0xFF4C8FD6 to R.string.color_blue,
)

private val boxColors = listOf(
    0L to R.string.text_box_none,
    0x99000000 to R.string.color_shade,
    0xFF000000 to R.string.color_black,
    0xFFFFFFFF to R.string.color_white,
    0xFFF6D34B to R.string.color_yellow,
    0xFFE2543E to R.string.color_red,
)

/** Takes the place of the timeline, so that the picture stays in view while a title is edited. */
@Composable
fun TextPanel(vm: EditorViewModel, view: ProjectView, clip: ClipView, style: TextStyle, modifier: Modifier = Modifier) {
    // The field may be blank for a moment; the project keeps the last real words meanwhile.
    var typed by remember(clip.id, vm.restored) { mutableStateOf(vm.selectedClip?.style?.text ?: style.text) }
    fun change(edit: TextStyle.() -> TextStyle) = vm.setText(style.copy(text = typed).edit())

    Column(
        modifier.fillMaxSize().background(Palette.Ground).verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = typed,
                onValueChange = {
                    typed = it
                    change { copy(text = it) }
                },
                modifier = Modifier.weight(1f).testTag("text field"),
                label = { Text(stringResource(R.string.text)) },
                maxLines = 4,
                shape = MaterialTheme.shapes.medium,
            )
            TextButton(vm::closeText) { Text(stringResource(R.string.done)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LetterToggle("B", R.string.bold, style.bold, FontStyleSpec(fontWeight = FontWeight.Bold)) { change { copy(bold = it) } }
            LetterToggle("I", R.string.italic, style.italic, FontStyleSpec(fontStyle = FontStyle.Italic)) { change { copy(italic = it) } }
            Box(Modifier.size(10.dp))
            Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AlignOption(Align.Start, R.string.align_start, style.align) { change { copy(align = it) } }
                AlignOption(Align.Center, R.string.align_center, style.align) { change { copy(align = it) } }
                AlignOption(Align.End, R.string.align_end, style.align) { change { copy(align = it) } }
            }
        }
        Setting(R.string.text_size) {
            Slider(
                value = style.size.toFloat(),
                onValueChange = { change { copy(size = it.roundToInt()) } },
                valueRange = 20f..300f,
                modifier = Modifier.weight(1f).widthIn(max = 420.dp),
                colors = SliderDefaults.colors(inactiveTrackColor = Palette.Line),
            )
        }
        Setting(R.string.text_color) { Swatches(textColors, style.color) { change { copy(color = it) } } }
        Setting(R.string.text_box) { Swatches(boxColors, style.background) { change { copy(background = it) } } }
        Setting(R.string.duration) { Length(vm, view, clip) }
    }
}

@Composable
private fun Setting(title: Int, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(title), color = Palette.Dim, style = MaterialTheme.typography.labelLarge)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

@Composable
private fun Length(vm: EditorViewModel, view: ProjectView, clip: ClipView) {
    val rate = view.rate
    val frames = rate.sampleToFrame(clip.endSample) - rate.sampleToFrame(clip.startSample)
    val second = (rate.num + rate.den - 1L) / rate.den
    Step("−1 s", R.string.shorter_second, "shorter second") { vm.changeLength(-second) }
    Step(stringResource(R.string.frame_back_short), R.string.shorter_frame, "shorter frame") { vm.changeLength(-1) }
    Text(rate.timecode(frames), Modifier.padding(horizontal = 8.dp), style = Timecode)
    Step(stringResource(R.string.frame_forward_short), R.string.longer_frame, "longer frame") { vm.changeLength(1) }
    Step("+1 s", R.string.longer_second, "longer second") { vm.changeLength(second) }
}

@Composable
private fun Step(text: String, description: Int, tag: String, onClick: () -> Unit) {
    val spoken = stringResource(description)
    TextButton(onClick, Modifier.testTag(tag).semantics { contentDescription = spoken }) { Text(text) }
}

@Composable
private fun LetterToggle(letter: String, description: Int, on: Boolean, font: FontStyleSpec, onChange: (Boolean) -> Unit) {
    val spoken = stringResource(description)
    Box(
        Modifier.size(48.dp).clip(MaterialTheme.shapes.medium).background(if (on) Palette.Ink else Palette.Raised)
            .toggleable(on, role = Role.Switch, onValueChange = onChange).semantics { contentDescription = spoken },
        contentAlignment = Alignment.Center,
    ) { Text(letter, color = if (on) Palette.OnClip else Palette.Ink, style = MaterialTheme.typography.titleMedium.merge(font)) }
}

@Composable
private fun AlignOption(align: Align, description: Int, current: Align, onPick: (Align) -> Unit) {
    val on = align == current
    val spoken = stringResource(description)
    Box(
        Modifier.size(48.dp).clip(MaterialTheme.shapes.medium).background(if (on) Palette.Ink else Palette.Raised)
            .selectable(on, role = Role.RadioButton) { onPick(align) }.semantics { contentDescription = spoken },
        contentAlignment = Alignment.Center,
    ) {
        val side = when (align) {
            Align.Start -> Alignment.Start
            Align.Center -> Alignment.CenterHorizontally
            Align.End -> Alignment.End
        }
        Column(Modifier.size(20.dp, 14.dp), Arrangement.SpaceBetween, side) {
            for (width in listOf(20, 12, 16)) Box(Modifier.size(width.dp, 2.dp).background(if (on) Palette.OnClip else Palette.Ink))
        }
    }
}

@Composable
private fun Swatches(colors: List<Pair<Long, Int>>, current: Long, onPick: (Long) -> Unit) {
    Row(Modifier.selectableGroup()) {
        for ((color, name) in colors) {
            val on = color == current
            val spoken = stringResource(name)
            Box(
                Modifier.heightIn(min = 48.dp).size(48.dp).clip(CircleShape)
                    .selectable(on, role = Role.RadioButton) { onPick(color) }.semantics { contentDescription = spoken }
                    .then(if (on) Modifier.border(2.dp, Palette.Ink, CircleShape) else Modifier).padding(7.dp)
                    .border(1.dp, Palette.Dim, CircleShape).background(Color(color), CircleShape),
                contentAlignment = Alignment.Center,
            ) { if (color == 0L) Text("∅", color = Palette.Dim) }
        }
    }
}
