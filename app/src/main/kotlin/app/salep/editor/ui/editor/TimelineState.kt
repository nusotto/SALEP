package app.salep.editor.ui.editor

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.salep.editor.core.ClipView
import app.salep.editor.core.SAMPLE_RATE
import kotlin.math.roundToLong

/** A clip under the finger. Nothing changes in the project until it is let go. */
data class ClipDrag(
    val clip: Int,
    /** The track it hovers over. */
    val track: Int,
    /** Where the finger wants it, as a raw sample. */
    val at: Long,
    /** Where the core would put it, or null if it may not go there. */
    val landing: Long?,
    val length: Long,
)

data class ClipTrim(val clip: Int, val end: Boolean, val at: Long, val landing: Long)

/** A track header under the finger, in rows counted from the top. */
data class TrackDrag(val from: Int, val to: Int)

/**
 * What the timeline shows. Time stays in whole samples; only the last step to pixels divides.
 * [originSample] sits under the playhead line in the middle.
 */
@Stable
class TimelineState {
    var originSample by mutableLongStateOf(0L)
    var samplesPerPx by mutableLongStateOf(250L)
        private set
    var width by mutableIntStateOf(0)
    var clipDrag by mutableStateOf<ClipDrag?>(null)
    var trim by mutableStateOf<ClipTrim?>(null)
    var trackDrag by mutableStateOf<TrackDrag?>(null)
    var trackDragOffset by mutableFloatStateOf(0f)

    /** Where the dragging finger is, from the left of the lanes. */
    var fingerX = 0f

    /** Repeats the current drag after the timeline moved underneath it. */
    var dragAgain: (() -> Unit)? = null

    /** Keeps the part of a pinch that is too small for a whole sample. */
    private var exactScale = 250.0

    fun zoom(factor: Float) {
        if (factor <= 0f) return
        exactScale = (exactScale / factor).coerceIn(MIN_SCALE, MAX_SCALE)
        samplesPerPx = exactScale.roundToLong()
    }

    /** Left edge of [sample] in pixels. Neighbours that share a sample share the pixel. */
    fun x(sample: Long): Long = width / 2 + Math.floorDiv(sample - originSample, samplesPerPx)

    fun samples(px: Float): Long = (px * samplesPerPx).roundToLong()

    fun start(clip: ClipView): Long = trim?.takeIf { it.clip == clip.id && !it.end }?.landing ?: clip.startSample

    fun end(clip: ClipView): Long = trim?.takeIf { it.clip == clip.id && it.end }?.landing ?: clip.endSample

    private companion object {
        const val MIN_SCALE = 2.0

        /** About two hours across a phone. */
        const val MAX_SCALE = SAMPLE_RATE * 6.0
    }
}
