package app.salep.editor.ui.editor

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.salep.editor.R
import app.salep.editor.core.ProjectView
import app.salep.editor.ui.theme.Palette
import kotlin.math.roundToLong

/** Room at both sides, so that the very start and end are easy to hit. */
private val Margin = 16.dp

/** The whole film at a glance. A finger on it goes there, however far that is. */
@Composable
fun Overview(vm: EditorViewModel, view: ProjectView) {
    if (view.durationFrames == 0L) return
    val name = stringResource(R.string.overview)
    val frames by rememberUpdatedState(view.durationFrames)
    Box(
        Modifier.fillMaxWidth().height(40.dp).testTag("overview").systemGestureExclusion()
            .semantics {
                contentDescription = name
                stateDescription = view.rate.timecode(vm.playhead)
                progressBarRangeInfo = ProgressBarRangeInfo(vm.playhead.toFloat(), 0f..view.durationFrames.toFloat())
                setProgress { vm.seek(it.roundToLong()); true }
            }
            .pointerInput(vm) {
                fun goTo(x: Float) {
                    val part = (x - Margin.toPx()) / (size.width - 2 * Margin.toPx())
                    val frame = (part.coerceIn(0f, 1f).toDouble() * frames).roundToLong()
                    if (frame != vm.playhead) vm.seek(frame)
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    goTo(down.position.x)
                    drag(down.id) {
                        it.consume()
                        goTo(it.position.x)
                    }
                }
            }
            .padding(horizontal = Margin, vertical = 12.dp)
            // Each with a layer of its own: the clips stay as they are while the playhead moves over them.
            .graphicsLayer().drawBehind { film(view) }
            .graphicsLayer().drawBehind { window(vm.timeline, view) },
    )
}

/** Where [sample] lies across the whole width. */
private fun DrawScope.x(sample: Long, view: ProjectView): Float {
    val length = view.rate.frameToSample(view.durationFrames).toDouble()
    return (sample / length * size.width).toFloat().coerceIn(0f, size.width)
}

private fun DrawScope.film(view: ProjectView) {
    drawRect(Palette.Well)
    val height = size.height / view.tracks.size
    view.tracks.asReversed().forEachIndexed { row, track ->
        for (clip in track.clips) {
            val left = x(clip.startSample, view)
            val box = Size((x(clip.endSample, view) - left).coerceAtLeast(1f), (height - 1f).coerceAtLeast(1f))
            drawRect(Palette.of(view.kindOf(clip)), Offset(left, row * height), box, alpha = 0.7f)
        }
    }
}

/** The playhead, and what the timeline below shows of the film. */
private fun DrawScope.window(timeline: TimelineState, view: ProjectView) {
    val half = timeline.samples(timeline.width / 2f)
    val from = x(timeline.shownSample - half, view)
    val to = x(timeline.shownSample + half, view)
    val rim = 4.dp.toPx()
    drawRect(Palette.Ink, Offset(from, -rim), Size(to - from, size.height + 2 * rim), alpha = 0.6f, style = Stroke(1.dp.toPx()))
    val line = 2.dp.toPx()
    drawRect(Palette.Ink, Offset(x(timeline.shownSample, view) - line / 2, -rim), Size(line, size.height + 2 * rim))
}
