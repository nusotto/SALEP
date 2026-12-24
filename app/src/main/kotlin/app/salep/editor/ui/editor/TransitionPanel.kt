package app.salep.editor.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.salep.editor.R
import app.salep.editor.core.CutView
import app.salep.editor.core.ProjectView
import app.salep.editor.core.SAMPLE_RATE
import app.salep.editor.core.TransitionKind
import app.salep.editor.core.TransitionKind.*
import app.salep.editor.ui.label
import app.salep.editor.ui.theme.Palette
import app.salep.editor.ui.theme.Timecode
import kotlin.math.roundToLong

/** The old picture leaves as a thing of its own, which takes some time to see. */
internal val Things = listOf(Tumble, Fling, Leaf, Twirl, Nail, Page, Fold, Shatter)

private val groups = listOf(
    R.string.transitions_soft to listOf(Crossfade, FadeBlack, FadeWhite, Blur),
    R.string.transitions_edge to listOf(PushLeft, PushRight, PushUp, PushDown, WipeLeft, WipeRight, WipeUp, WipeDown),
    R.string.transitions_shape to listOf(Circle, Clock, Door, Blinds),
    R.string.transitions_motion to listOf(Zoom, Spin, Pixelate, Dissolve),
    R.string.transitions_things to Things,
    R.string.transitions_funny to listOf(Bounce, Jelly, Melt, Blink),
)

private val Gap = 8.dp
private val TileWidth = 104.dp

/** Room for four tiles that are easy to hit and to tell apart. */
private val WideEnough = 328.dp

/** Takes the place of the timeline, so that the picture above can show what is picked. */
@Composable
fun TransitionPanel(vm: EditorViewModel, view: ProjectView, cut: CutView, modifier: Modifier = Modifier) {
    val picked = cut.transition?.kind
    Column(modifier.fillMaxWidth().background(Palette.Ground)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.transition), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            val everywhere = stringResource(R.string.transition_everywhere)
            TextButton(
                vm::setTransitionEverywhere,
                Modifier.semantics { contentDescription = everywhere },
                enabled = (view.trackOf(vm.editedCut)?.clips?.count { it.cut != null } ?: 0) > 1,
            ) { Text(stringResource(R.string.transition_everywhere_short), Modifier.clearAndSetSemantics { }) }
            TextButton(vm::closeCut) { Text(stringResource(R.string.done)) }
        }
        BoxWithConstraints(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            // The groups come in fours.
            val columns = if (maxWidth < WideEnough * 2) 4 else 8
            val tile = Modifier.width(((maxWidth - Gap * (columns - 1)) / columns).coerceAtMost(TileWidth))
            Column(
                Modifier.verticalScroll(rememberScrollState()).selectableGroup().padding(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(Gap),
            ) {
                Tile(null, picked == null, tile) { vm.setTransition(null) }
                for ((title, kinds) in groups) {
                    Text(
                        stringResource(title), Modifier.padding(top = 6.dp).semantics { heading() },
                        color = Palette.Dim, style = MaterialTheme.typography.labelLarge,
                    )
                    for (row in kinds.chunked(columns)) Row(horizontalArrangement = Arrangement.spacedBy(Gap)) {
                        for (kind in row) Tile(kind, picked == kind, tile) { vm.setTransition(kind) }
                    }
                }
            }
        }
        Length(vm, view, cut)
    }
}

@Composable
private fun Tile(kind: TransitionKind?, on: Boolean, modifier: Modifier, onPick: () -> Unit) {
    val name = stringResource(kind?.label ?: R.string.transition_none)
    val shape = MaterialTheme.shapes.small
    // The one in use may be further down when the panel opens.
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(Unit) { if (on) view.bringIntoView() }
    Column(
        modifier.bringIntoViewRequester(view).selectable(on, role = Role.RadioButton, onClick = onPick)
            .semantics(mergeDescendants = true) { contentDescription = name },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Canvas(
            Modifier.fillMaxWidth().height(44.dp)
                .then(if (on) Modifier.border(2.dp, Palette.Ink, shape).padding(4.dp) else Modifier)
                .clip(if (on) MaterialTheme.shapes.extraSmall else shape),
        ) { transition(kind, Palette.Line, Palette.Dim) }
        Text(
            name, Modifier.clearAndSetSemantics { }, color = if (on) Palette.Ink else Palette.Dim,
            style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun Length(vm: EditorViewModel, view: ProjectView, cut: CutView) {
    val len = cut.transition?.len
    val name = stringResource(R.string.transition_length)
    val locale = LocalConfiguration.current.locales[0]
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.duration), Modifier.clearAndSetSemantics { }, color = Palette.Dim, style = MaterialTheme.typography.labelLarge)
        Slider(
            value = (len ?: 1).toFloat(),
            onValueChange = { vm.stretchTransition(it.roundToLong()) },
            modifier = Modifier.weight(1f).widthIn(max = 420.dp).semantics { contentDescription = name },
            enabled = len != null && cut.longest > 1,
            valueRange = 1f..cut.longest.coerceAtLeast(2).toFloat(),
            onValueChangeFinished = vm::finishStretching,
            colors = SliderDefaults.colors(inactiveTrackColor = Palette.Line),
        )
        val seconds = view.rate.frameToSample(len ?: 0) / SAMPLE_RATE.toFloat()
        Text(
            if (len == null) "" else String.format(locale, "%.2f s", seconds),
            Modifier.width(52.dp), style = Timecode, textAlign = TextAlign.End, softWrap = false,
        )
    }
}
