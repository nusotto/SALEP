package app.salep.editor.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.salep.editor.R
import app.salep.editor.core.CutView
import app.salep.editor.core.ProjectView
import app.salep.editor.core.TransitionKind
import app.salep.editor.core.TransitionKind.*
import app.salep.editor.ui.label
import app.salep.editor.ui.theme.Palette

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

/** Takes the place of the timeline, so that the picture above can show what is picked. */
@Composable
fun TransitionPanel(vm: EditorViewModel, view: ProjectView, cut: CutView, modifier: Modifier = Modifier) {
    val picked = cut.transition?.kind
    Column(modifier.fillMaxWidth().background(Palette.Ground)) {
        PanelHead(R.string.transition, vm::closeCut) {
            val everywhere = stringResource(R.string.transition_everywhere)
            TextButton(
                vm::setTransitionEverywhere,
                Modifier.semantics { contentDescription = everywhere },
                enabled = (view.trackOf(vm.editedCut)?.clips?.count { it.cut != null } ?: 0) > 1,
            ) { Text(stringResource(R.string.transition_everywhere_short), Modifier.clearAndSetSemantics { }) }
        }
        TileGrid(Modifier.weight(1f)) { columns, tile ->
            Tile(null, picked == null, tile) { vm.setTransition(null) }
            for ((title, kinds) in groups) {
                Text(
                    stringResource(title), Modifier.padding(top = 6.dp).semantics { heading() },
                    color = Palette.Dim, style = MaterialTheme.typography.labelLarge,
                )
                TileRows(kinds, columns) { Tile(it, picked == it, tile) { vm.setTransition(it) } }
            }
        }
        Length(vm, view, cut)
    }
}

@Composable
private fun Tile(kind: TransitionKind?, on: Boolean, modifier: Modifier, onPick: () -> Unit) =
    Tile(stringResource(kind?.label ?: R.string.none), on, modifier, onPick) { transition(kind, Palette.Line, Palette.Dim) }

@Composable
private fun Length(vm: EditorViewModel, view: ProjectView, cut: CutView) = LengthRow(
    R.string.transition_length, cut.transition?.len, cut.longest, view.rate, vm::stretchTransition, vm::finishStretching,
)
