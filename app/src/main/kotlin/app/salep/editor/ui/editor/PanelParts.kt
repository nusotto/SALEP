package app.salep.editor.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.salep.editor.R
import app.salep.editor.core.ClipView
import app.salep.editor.core.Kind
import app.salep.editor.core.ProjectView
import app.salep.editor.ui.theme.Palette
import app.salep.editor.ui.theme.Timecode
import kotlinx.coroutines.delay

/** What can take the place of the timeline. */
enum class Panel {
    Text, Speed, Sound, Place, Motion, Crop, Stickers, Canvas,
    ;

    /** Whether there is anything to set for [clip], or without one. */
    fun fits(view: ProjectView, clip: ClipView?): Boolean = if (clip == null) this == Stickers || this == Canvas else when (this) {
        Text -> clip.style != null
        Speed -> view.hasSpeed(clip)
        Sound -> view.hasSound(clip)
        Place, Motion -> view.kindOf(clip) != Kind.Audio
        Crop -> view.kindOf(clip).isPicture
        Stickers, Canvas -> false
    }
}

/** Whether the clip runs, rather than standing still. */
internal fun ProjectView.hasSpeed(clip: ClipView) = clip.speed > 0 && kindOf(clip).let { it == Kind.Video || it == Kind.Audio }

/** The name of a panel, and the way out of it. */
@Composable
internal fun PanelHead(title: Int, onDone: () -> Unit, more: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        more()
        TextButton(onDone) { Text(stringResource(R.string.done)) }
    }
}

/** A panel of settings, one below the other. */
@Composable
internal fun SettingsPanel(
    title: Int, onDone: () -> Unit, modifier: Modifier, more: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth().background(Palette.Ground)) {
        PanelHead(title, onDone, more)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp), content = content,
        )
    }
}

@Composable
internal fun Setting(title: Int, value: String = "", content: @Composable RowScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.widthIn(max = PanelWidth).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(title), Modifier.weight(1f), color = Palette.Dim, style = MaterialTheme.typography.labelLarge)
            if (value.isNotEmpty()) Text(value, style = Timecode)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

/** Beyond this a finger would have to travel for nothing. */
internal val PanelWidth = 420.dp

/** A slider that says what it sets and, as a screen reader puts it, to what. */
@Composable
internal fun ValueSlider(
    name: Int, shown: String, value: Float, range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit, onDone: () -> Unit, modifier: Modifier = Modifier,
) {
    val spoken = stringResource(name)
    Slider(
        value, onChange,
        modifier.widthIn(max = PanelWidth).fillMaxWidth().semantics {
            contentDescription = spoken
            stateDescription = shown
        },
        valueRange = range, onValueChangeFinished = onDone,
        colors = SliderDefaults.colors(inactiveTrackColor = Palette.Line),
    )
}

/** Choices of which one is in use, in as many rows as they need. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Choices(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    FlowRow(
        modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
    ) { content() }
}

@Composable
internal fun Choice(text: String, on: Boolean, modifier: Modifier = Modifier, onPick: () -> Unit) {
    Box(
        modifier.clip(MaterialTheme.shapes.medium).background(if (on) Palette.Ink else Palette.Raised)
            .selectable(on, role = Role.RadioButton, onClick = onPick)
            .heightIn(min = 44.dp).widthIn(min = 52.dp).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (on) Palette.OnClip else Palette.Ink, style = MaterialTheme.typography.labelLarge, softWrap = false) }
}

/** A small button whose text needs explaining when it is only heard. */
@Composable
internal fun Step(text: String, description: Int, tag: String, onClick: () -> Unit) {
    val spoken = stringResource(description)
    TextButton(onClick, Modifier.testTag(tag).semantics { contentDescription = spoken }) { Text(text, Modifier.clearAndSetSemantics { }) }
}

/** Takes one step, or keeps going while it is held. Tells whether a step is the first of its press. */
@Composable
internal fun StepButton(icon: ImageVector, description: String, enabled: Boolean, onStep: (first: Boolean) -> Unit) {
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val step by rememberUpdatedState(onStep)
    val patience = LocalViewConfiguration.current.longPressTimeoutMillis
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(pressed) {
        if (!pressed) return@LaunchedEffect
        try {
            delay(patience)
            held = true
            step(true)
            while (true) {
                delay(STEP_MS)
                step(false)
            }
        } finally {
            held = false
        }
    }
    // Letting go ends a long hold; it is not one more step.
    IconButton({ if (!held) onStep(true) }, enabled = enabled, interactionSource = press) { Icon(icon, description) }
}

private const val STEP_MS = 60L

@Composable
internal fun Swatches(colors: List<Pair<Long, Int>>, current: Long, modifier: Modifier = Modifier, onPick: (Long) -> Unit) {
    Choices(modifier) {
        for ((color, name) in colors) {
            val on = color == current
            val spoken = stringResource(name)
            Box(
                Modifier.size(48.dp).clip(CircleShape)
                    .selectable(on, role = Role.RadioButton) { onPick(color) }.semantics { contentDescription = spoken }
                    .then(if (on) Modifier.border(2.dp, Palette.Ink, CircleShape) else Modifier).padding(7.dp)
                    .border(1.dp, Palette.Dim, CircleShape).background(Color(color), CircleShape),
                contentAlignment = Alignment.Center,
            ) { if (color == 0L) Text("∅", color = Palette.Dim) }
        }
    }
}
