package app.salep.editor.ui.editor

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.salep.editor.core.ClipView
import app.salep.editor.core.ProjectView
import app.salep.editor.core.SAMPLE_RATE
import kotlin.math.abs
import kotlin.math.roundToLong

/** Where a clip under the finger is to go. */
sealed interface Spot {
    data class On(val track: Int) : Spot

    /** On a track of its own, which goes in below so many [rows] from the top. */
    data class Between(val rows: Int) : Spot
}

/** A clip under the finger. Nothing changes in the project until it is let go. */
data class ClipDrag(
    val clip: Int,
    val spot: Spot,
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
 * [originSample] is where the playhead is. It sits under the line in the middle, except for the
 * moment that the picture takes to follow a tap.
 */
@Stable
class TimelineState {
    var originSample by mutableLongStateOf(0L)
    var samplesPerPx by mutableLongStateOf(250L)
        private set
    var width by mutableIntStateOf(0)

    /** How close to a cut a finger has to come to land on it, in pixels. */
    var reach = 0f
    var clipDrag by mutableStateOf<ClipDrag?>(null)
    var trim by mutableStateOf<ClipTrim?>(null)
    var trackDrag by mutableStateOf<TrackDrag?>(null)
    var trackDragOffset by mutableFloatStateOf(0f)

    /** How far the picture still has to go to [originSample]. */
    var lag by mutableLongStateOf(0L)

    /** Counts the taps, each of which sets off the picture anew. */
    var glides by mutableIntStateOf(0)
        private set

    /** What is in the middle of the picture right now. */
    val shownSample: Long get() = originSample - lag

    /** How far the tracks are scrolled, and how much of them is in sight. */
    val rows = ScrollState(0)
    var rowsHeight = 0

    /** Where the dragging finger is, from the left of the lanes. */
    var fingerX = 0f

    /** The same from the top of what is in sight, or null until it goes up or down. */
    var fingerY: Float? = null

    /** Repeats the current drag after the timeline moved underneath it. */
    var dragAgain: (() -> Unit)? = null

    fun endDrag() {
        dragAgain = null
        fingerY = null
    }

    /** Keeps the part of a pinch that is too small for a whole sample. */
    private var exactScale = 250.0

    fun zoom(factor: Float) {
        if (factor <= 0f) return
        exactScale = (exactScale / factor).coerceIn(MIN_SCALE, MAX_SCALE)
        samplesPerPx = exactScale.roundToLong()
    }

    /** Left edge of [sample] in pixels. Neighbours that share a sample share the pixel. */
    fun x(sample: Long): Long = width / 2 + Math.floorDiv(sample - shownSample, samplesPerPx)

    fun sampleAt(x: Float): Long = shownSample + samples(x - width / 2)

    /** Lets [move] change the playhead, and the picture follow from where it is now. */
    fun glide(move: () -> Unit) {
        val shown = shownSample
        move()
        lag = originSample - shown
        glides++
    }

    fun samples(px: Float): Long = (px * samplesPerPx).roundToLong()

    /**
     * Which of [clips] are in sight or within [beyond] pixels of that, by their places in the list.
     * They follow one another, as they do on a track. One that a finger holds always counts, or the
     * finger would lose it.
     */
    fun inSight(clips: List<ClipView>, beyond: Int): List<Int> {
        val from = shownSample - (width / 2 + beyond) * samplesPerPx
        val to = shownSample + (width - width / 2 + beyond) * samplesPerPx
        val first = clips.binarySearch { if (it.endSample <= from) -1 else 1 }.inv()
        val end = clips.binarySearch { if (it.startSample < to) -1 else 1 }.inv()
        val held = listOfNotNull(clipDrag?.clip, trim?.clip).map { id -> clips.indexOfFirst { it.id == id } }
        return ((first until end) + held.filter { it >= 0 && it !in first until end }).sorted()
    }

    /**
     * The start or end of a clip, or one of the [keys], within [reach] of [sample]. None once frames
     * are wider than that, because then each of them is easy enough to hit.
     */
    fun cutNear(sample: Long, view: ProjectView, keys: List<Long> = emptyList()): Long? {
        val reach = samples(reach)
        if (view.rate.frameToSample(1) >= reach) return null
        // Asked for every step of a finger, so it makes no lists.
        var nearest = 0L
        var gap = Long.MAX_VALUE
        fun consider(at: Long) {
            if (abs(at - sample) < gap) {
                nearest = at
                gap = abs(at - sample)
            }
        }
        for (track in view.tracks) for (clip in track.clips) {
            consider(clip.startSample)
            consider(clip.endSample)
        }
        keys.forEach(::consider)
        return nearest.takeIf { gap <= reach }
    }

    /** Whether every clip is where the project has it, and not under a finger. */
    val steady: Boolean get() = trim == null && clipDrag == null

    fun start(clip: ClipView): Long = trim?.takeIf { it.clip == clip.id && !it.end }?.landing ?: clip.startSample

    fun end(clip: ClipView): Long = trim?.takeIf { it.clip == clip.id && it.end }?.landing ?: clip.endSample

    private companion object {
        const val MIN_SCALE = 2.0

        /** About two hours across a phone. */
        const val MAX_SCALE = SAMPLE_RATE * 6.0
    }
}
