package app.salep.editor.ui.editor

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.salep.editor.R
import app.salep.editor.core.ClipView
import app.salep.editor.core.SAMPLE_RATE
import app.salep.editor.ui.decimal
import kotlin.math.abs
import kotlin.math.roundToInt

/** Volumes are in thousandths of how loud the file is. */
private const val AS_IT_IS = 1000
private const val LOUDEST = 2000

/** In seconds. */
private const val LONGEST_FADE = 10f

@Composable
fun SoundPanel(vm: EditorViewModel, clip: ClipView, modifier: Modifier = Modifier) {
    val sound = clip.sound
    SettingsPanel(R.string.sound, vm::closePanel, modifier) {
        val volume = stringResource(R.string.percent, sound.volume / 10)
        Setting(R.string.volume, volume) {
            ValueSlider(
                R.string.volume, volume, sound.volume.toFloat(), 0f..LOUDEST.toFloat(),
                onChange = {
                    val near = (it / 10).roundToInt() * 10
                    vm.setSound(sound.copy(volume = if (abs(near - AS_IT_IS) <= 30) AS_IT_IS else near))
                },
                onDone = vm::settle,
            )
        }
        val longest = ((clip.endSample - clip.startSample) / SAMPLE_RATE.toFloat()).coerceIn(0.1f, LONGEST_FADE)
        Fade(R.string.fade_in, sound.fadeIn, longest, vm::settle) { vm.setSound(sound.copy(fadeIn = it)) }
        Fade(R.string.fade_out, sound.fadeOut, longest, vm::settle) { vm.setSound(sound.copy(fadeOut = it)) }
    }
}

/** From nothing to [longest] seconds, in tenths. [len] is in samples. */
@Composable
private fun Fade(name: Int, len: Long, longest: Float, onDone: () -> Unit, onChange: (Long) -> Unit) {
    val tenth = SAMPLE_RATE / 10
    val shown = stringResource(R.string.seconds, decimal(len * 1000 / SAMPLE_RATE))
    Setting(name, shown) {
        ValueSlider(
            name, shown, len / SAMPLE_RATE.toFloat(), 0f..longest,
            onChange = { onChange((it * 10).roundToInt() * tenth) }, onDone = onDone,
        )
    }
}
