package app.salep.editor.ui.editor

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import app.salep.editor.R
import app.salep.editor.core.ClipView
import app.salep.editor.core.ProjectView
import app.salep.editor.ui.decimal
import app.salep.editor.ui.theme.Palette
import app.salep.editor.ui.theme.Timecode
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/** Speeds are in thousandths. */
internal const val NORMAL_SPEED = 1000

private val presets = listOf(250, 500, 1000, 1500, 2000, 4000)

internal fun speedLabel(speed: Int) = decimal(speed.toLong()) + "×"

/** The slider has normal speed in the middle, and as much way to a tenth of it as to ten times. */
private fun speedAt(place: Float): Int {
    if (abs(place) < 0.02f) return NORMAL_SPEED
    val exact = NORMAL_SPEED * 10f.pow(place)
    val step = if (exact < 1000) 10 else if (exact < 3000) 50 else 100
    return (exact / step).roundToInt() * step
}

@Composable
fun SpeedPanel(vm: EditorViewModel, view: ProjectView, clip: ClipView, modifier: Modifier = Modifier) {
    // Clips move when the speed does, so that has to wait until the finger is gone.
    var place by remember(clip.id, clip.speed) { mutableStateOf<Float?>(null) }
    val speed = place?.let(::speedAt) ?: clip.speed
    val rate = view.rate
    SettingsPanel(R.string.speed, vm::closePanel, modifier) {
        Setting(R.string.speed, speedLabel(speed)) {
            ValueSlider(
                R.string.speed_of_clip, speedLabel(speed), place ?: log10(clip.speed / NORMAL_SPEED.toFloat()), -1f..1f,
                onChange = { place = it },
                onDone = {
                    place?.let { vm.setSpeed(speedAt(it)) }
                    place = null
                },
            )
        }
        Choices { for (it in presets) Choice(speedLabel(it), it == speed) { vm.setSpeed(it) } }
        val frames = rate.sampleToFrame(clip.endSample) - rate.sampleToFrame(clip.startSample)
        Setting(R.string.duration) { Text(rate.timecode(frames), Modifier.testTag("clip length"), style = Timecode) }
        if (view.hasSound(clip)) {
            Text(stringResource(R.string.speed_and_pitch), color = Palette.Dim, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
