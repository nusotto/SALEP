package app.salep.editor.ui.editor

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.salep.editor.R
import app.salep.editor.core.ClipView
import app.salep.editor.core.Kind
import app.salep.editor.core.Placement
import app.salep.editor.core.ProjectView
import app.salep.editor.ui.decimal
import app.salep.editor.ui.theme.Icons
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

private const val HALF_TURN = 1800

/** The same angle between half a turn to the left and half a turn to the right. */
private fun shortest(rotation: Int) = (rotation + HALF_TURN - 1).mod(2 * HALF_TURN) - HALF_TURN + 1

private fun near(value: Int, step: Int, reach: Int): Int {
    val target = (value / step.toFloat()).roundToInt() * step
    return if (abs(value - target) <= reach) target else value
}

/** Every number of a placement, and the keys that hold it at a moment. */
@Composable
fun PlacePanel(vm: EditorViewModel, view: ProjectView, clip: ClipView, modifier: Modifier = Modifier) {
    // Only keys and changes give it another value, not every step of the playhead.
    val placement by remember(vm, clip) { derivedStateOf { vm.placementOf(clip) } }
    fun change(edit: Placement.() -> Placement) = vm.setPlacement(placement.edit())
    SettingsPanel(R.string.place, vm::closePanel, modifier, more = { Keys(vm, clip) }) {
        Choices {
            if (view.kindOf(clip) != Kind.Text) {
                Action(R.string.fit) { vm.fit(cover = false) }
                Action(R.string.fill) { vm.fit(cover = true) }
            }
            Action(R.string.quarter_turn) { vm.setPlacement(placement.copy(rotation = placement.rotation + QUARTER)); vm.settle() }
            Choice(stringResource(R.string.mirror), clip.mirror) { vm.mirror(!clip.mirror) }
            Action(R.string.reset, vm::resetPlacement)
        }
        Fine(vm, R.string.position_across, "${(placement.x - MIDDLE) * view.width / 1000} px", placement.x - MIDDLE, 1, -1000f..1000f) {
            change { copy(x = MIDDLE + it) }
        }
        Fine(vm, R.string.position_down, "${(placement.y - MIDDLE) * view.height / 1000} px", placement.y - MIDDLE, 1, -1000f..1000f) {
            change { copy(y = MIDDLE + it) }
        }
        val size = stringResource(R.string.percent, (placement.scale / 10f).roundToInt())
        FineSlider(
            vm, R.string.text_size, size, log10(placement.scale / 1000f), -1f..0.7f,
            onSlide = { change { copy(scale = if (abs(it) < 0.02f) 1000 else (100 * 10f.pow(it)).roundToInt() * 10) } },
            onStep = { change { copy(scale = scale + it * 10) } },
        )
        val angle = shortest(placement.rotation)
        // Counted from where it is, so that keys do not send it around once more.
        FineSlider(
            vm, R.string.angle, decimal(angle * 100L) + "°", angle.toFloat(), -HALF_TURN.toFloat()..HALF_TURN.toFloat(),
            onSlide = { change { copy(rotation = rotation + near((it / 10).roundToInt() * 10, QUARTER, 30) - shortest(rotation)) } },
            onStep = { change { copy(rotation = rotation + it * 10) } },
        )
        FineSlider(
            vm, R.string.opacity, stringResource(R.string.percent, placement.opacity / 10), placement.opacity.toFloat(), 0f..1000f,
            onSlide = { change { copy(opacity = (it / 10).roundToInt() * 10) } },
            onStep = { change { copy(opacity = opacity + it * 10) } },
        )
    }
}

/** A button among the choices that does something once. */
@Composable
private fun Action(name: Int, onClick: () -> Unit) = Choice(stringResource(name), on = false, onPick = onClick)

/** A number that holds on to 0. */
@Composable
private fun Fine(
    vm: EditorViewModel, name: Int, shown: String, value: Int, step: Int, range: ClosedFloatingPointRange<Float>, onChange: (Int) -> Unit,
) = FineSlider(
    vm, name, shown, value.toFloat(), range,
    onSlide = { onChange(it.roundToInt().let { n -> if (abs(n) <= 10) 0 else n }) }, onStep = { onChange(value + it * step) },
)

/** A slider with a button at either end for the last little bit. */
@Composable
private fun FineSlider(
    vm: EditorViewModel, name: Int, shown: String, value: Float, range: ClosedFloatingPointRange<Float>,
    onSlide: (Float) -> Unit, onStep: (Int) -> Unit,
) {
    val title = stringResource(name)
    // Held down, a button goes on in the same step.
    fun step(first: Boolean, by: Int) {
        if (first) vm.settle()
        onStep(by)
    }
    Setting(name, shown) {
        Row(Modifier.widthIn(max = PanelWidth), verticalAlignment = Alignment.CenterVertically) {
            StepButton(Icons.Minus, stringResource(R.string.less_of, title), enabled = value > range.start) { step(it, -1) }
            ValueSlider(name, shown, value.coerceIn(range), range, onSlide, vm::settle, Modifier.weight(1f))
            StepButton(Icons.Plus, stringResource(R.string.more_of, title), enabled = value < range.endInclusive) { step(it, 1) }
        }
    }
}

/** Puts a key at the playhead or takes it away, and goes from one to the next. */
@Composable
private fun Keys(vm: EditorViewModel, clip: ClipView) {
    val before by remember(vm, clip) { derivedStateOf { clip.keys.lastOrNull { it < vm.timeline.originSample && it >= clip.startSample } } }
    val after by remember(vm, clip) { derivedStateOf { clip.keys.firstOrNull { it > vm.timeline.originSample && it < clip.endSample } } }
    val on by remember(vm, clip) { derivedStateOf { vm.isOnKey(clip) } }
    IconButton({ before?.let(vm::seekTo) }, enabled = before != null) { Icon(Icons.Back, stringResource(R.string.key_before)) }
    IconButton(vm::toggleKey) { Icon(if (on) Icons.KeyOn else Icons.Key, stringResource(if (on) R.string.key_drop else R.string.key_put)) }
    IconButton({ after?.let(vm::seekTo) }, enabled = after != null) { Icon(Icons.Forward, stringResource(R.string.key_after)) }
}
