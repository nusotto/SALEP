package app.salep.editor.ui.editor

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle as FontStyleSpec
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.salep.editor.R
import app.salep.editor.core.Align
import app.salep.editor.core.ClipView
import app.salep.editor.core.ProjectView
import app.salep.editor.core.TextStyle
import app.salep.editor.media.Font
import app.salep.editor.media.Fonts
import app.salep.editor.media.paintText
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
    0xFFF06CA8 to R.string.color_pink,
    0xFFF08A3C to R.string.color_orange,
    0xFF9B6FD8 to R.string.color_purple,
)

private val outlineColors = listOf(0L to R.string.outline_none) + textColors

/** Not quite solid, as shadows are. */
private val shadowColors = listOf(
    0L to R.string.shadow_none,
    0xCC000000 to R.string.color_black,
    0xCCFFFFFF to R.string.color_white,
    0xCCE2543E to R.string.color_red,
    0xCC4C8FD6 to R.string.color_blue,
    0xCCF06CA8 to R.string.color_pink,
)

/** In thousandths of the letters. */
private const val USUAL_OUTLINE = 60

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

    // Typing and sliding go on in one step; what is picked is one of its own.
    fun pick(edit: TextStyle.() -> TextStyle) {
        vm.settle()
        change(edit)
        vm.settle()
    }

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
            TextButton(vm::closePanel) { Text(stringResource(R.string.done)) }
        }
        Setting(R.string.look) { Looks(style) { pick { it.on(this) } } }
        Setting(R.string.font) { FontRow(style.font) { pick { copy(font = it) } } }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LetterToggle("B", R.string.bold, style.bold, FontStyleSpec(fontWeight = FontWeight.Bold)) { pick { copy(bold = it) } }
            LetterToggle("I", R.string.italic, style.italic, FontStyleSpec(fontStyle = FontStyle.Italic)) { pick { copy(italic = it) } }
            Box(Modifier.size(10.dp))
            Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AlignOption(Align.Start, R.string.align_start, style.align) { pick { copy(align = it) } }
                AlignOption(Align.Center, R.string.align_center, style.align) { pick { copy(align = it) } }
                AlignOption(Align.End, R.string.align_end, style.align) { pick { copy(align = it) } }
            }
        }
        Setting(R.string.text_size) {
            ValueSlider(
                R.string.text_size, "${style.size}", style.size.toFloat(), 20f..300f,
                onChange = { change { copy(size = it.roundToInt()) } }, onDone = vm::settle,
            )
        }
        Setting(R.string.text_color) { Swatches(textColors, style.color) { pick { copy(color = it) } } }
        Setting(R.string.outline) {
            Swatches(outlineColors, if (style.outline > 0) style.outlineColor else 0, Modifier.testTag("outline")) {
                pick { copy(outline = if (it == 0L) 0 else if (outline > 0) outline else USUAL_OUTLINE, outlineColor = it) }
            }
        }
        if (style.outline > 0) {
            Setting(R.string.outline_width) {
                ValueSlider(
                    R.string.outline_width, "${style.outline}", style.outline.toFloat(), 10f..200f,
                    onChange = { change { copy(outline = it.roundToInt()) } }, onDone = vm::settle,
                )
            }
        }
        Setting(R.string.shadow) {
            Swatches(shadowColors, style.shadow, Modifier.testTag("shadow")) { pick { copy(shadow = it) } }
        }
        Setting(R.string.text_box) { Swatches(boxColors, style.background) { pick { copy(background = it) } } }
        Setting(R.string.duration) { Length(vm, view, clip) }
    }
}

/** Ready-made looks, each as it would be drawn. */
@Composable
private fun Looks(style: TextStyle, onPick: (Look) -> Unit) {
    val (width, height) = with(LocalDensity.current) { 64.dp.roundToPx() to 44.dp.roundToPx() }
    LazyRow(Modifier.testTag("looks").selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(looks) { look ->
            val on = look.on(style) == style
            val name = stringResource(look.name)
            val drawn = remember { paintText(look.on(TextStyle("Aa", size = 430)), width, height, scale = 1)?.bitmap?.asImageBitmap() }
            Column(
                Modifier.width(72.dp).selectable(on, role = Role.RadioButton) { onPick(look) }
                    .semantics(mergeDescendants = true) { contentDescription = name },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    Modifier.size(72.dp, 48.dp).clip(MaterialTheme.shapes.small).background(Palette.Line)
                        .then(if (on) Modifier.border(2.dp, Palette.Ink, MaterialTheme.shapes.small) else Modifier),
                    contentAlignment = Alignment.Center,
                ) { if (drawn != null) Image(drawn, null, contentScale = ContentScale.None) }
                Text(
                    name, Modifier.clearAndSetSemantics { }, color = if (on) Palette.Ink else Palette.Dim,
                    style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The names of the fonts, each written in its own. */
@Composable
private fun FontRow(current: String, onPick: (String) -> Unit) {
    val own = stringResource(R.string.font_device)
    val names = remember(own) { listOf(Font("", own)) + Fonts.names }
    val at = names.indexOfFirst { it.id == current }.coerceAtLeast(0)
    LazyRow(
        Modifier.testTag("fonts").selectableGroup(), rememberLazyListState(at), horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        itemsIndexed(names) { i, font ->
            val on = i == at
            Box(
                Modifier.clip(MaterialTheme.shapes.medium).background(if (on) Palette.Ink else Palette.Raised)
                    .selectable(on, role = Role.RadioButton) { onPick(font.id) }.semantics { contentDescription = font.name }
                    .height(48.dp).padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    font.name, Modifier.clearAndSetSemantics { }, color = if (on) Palette.OnClip else Palette.Ink, softWrap = false,
                    fontFamily = remember(font.id) { FontFamily(Fonts.find(font.id)) }, style = MaterialTheme.typography.titleMedium,
                )
            }
        }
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
