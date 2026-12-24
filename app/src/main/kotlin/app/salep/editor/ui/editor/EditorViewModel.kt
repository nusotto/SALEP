package app.salep.editor.ui.editor

import android.net.Uri
import android.view.Surface
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.salep.editor.R
import app.salep.editor.core.ClipView
import app.salep.editor.core.Command
import app.salep.editor.core.EditException
import app.salep.editor.core.EditorSession
import app.salep.editor.core.Kind
import app.salep.editor.core.Placement
import app.salep.editor.core.ProjectView
import app.salep.editor.core.TextStyle
import app.salep.editor.core.TrackFlag
import app.salep.editor.media.MediaLibrary
import app.salep.editor.media.PreviewEngine
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Something to tell the person, with an optional name to fill in. */
data class Notice(@param:StringRes val text: Int, val name: String = "")

@Stable
class EditorViewModel(
    val session: EditorSession,
    private val engine: PreviewEngine,
    private val library: MediaLibrary,
    private val save: (String) -> Unit,
) : ViewModel() {
    val state: StateFlow<ProjectView> = session.state
    val timeline = TimelineState()

    /** The current frame. Changes only through [seek] and while playing. */
    var playhead by mutableLongStateOf(0L)
        private set
    var playing by mutableStateOf(false)
        private set
    /** Whether a time is being typed in place of the one the playhead is at. */
    var typingTime by mutableStateOf(false)
        private set
    var selected by mutableIntStateOf(NONE)
        private set
    var editingText by mutableStateOf(false)
        private set
    var notice by mutableStateOf<Notice?>(null)
        private set
    var missing by mutableStateOf(emptySet<Int>())
        private set

    private val view get() = state.value
    private var saveJob: Job? = null
    private var unsaved = false

    /** Whether the next change continues the gesture or text edit in progress. */
    private var merging = false

    init {
        engine.setProject(session)
        viewModelScope.launch { checkFiles() }
    }

    val selectedClip: ClipView? get() = view.clip(selected)

    // --- Playback ---

    fun seek(frame: Long) {
        if (playing) {
            engine.pause()
            playing = false
        }
        typingTime = false
        moveTo(frame)
        engine.seek(playhead)
    }

    /**
     * Moves the playhead to the frame under a finger, [x] pixels from the left of the lanes, or to
     * a cut beside it. Returns whether it was a cut.
     */
    fun goTo(x: Float): Boolean {
        val sample = timeline.sampleAt(x)
        val cut = timeline.cutNear(sample, view)
        timeline.glide { seek(if (cut != null) view.rate.sampleToFrame(cut) else view.rate.frameUnder(sample)) }
        return cut != null
    }

    fun togglePlay() {
        if (playing) {
            // Seeking to where it got to keeps picture and playhead on the same frame.
            seek(engine.frame)
        } else if (view.durationFrames > 0) {
            if (playhead >= view.durationFrames) seek(0)
            typingTime = false
            engine.play()
            playing = true
        }
    }

    fun typeTime() {
        if (playing) togglePlay()
        typingTime = true
    }

    /** Gives up what was typed. */
    fun stopTypingTime() {
        typingTime = false
    }

    /** Goes to the timecode that [figures] fill from the right, or stays if there are none. */
    fun goToTime(figures: String) = if (figures.isEmpty()) stopTypingTime() else seek(view.rate.frameAt(figures))

    /** Catches up with the engine; called on every screen refresh while playing. */
    fun follow() {
        // In this order, so that the last frame is not missed when the engine stops in between.
        playing = engine.playing
        moveTo(engine.frame)
    }

    fun setSurface(surface: Surface?, width: Int, height: Int) = engine.setSurface(surface, width, height)

    fun rest(on: Boolean) = engine.rest(on)

    /** Leaving the screen: stop, and write what is not written yet. */
    fun pauseAndSave() {
        if (playing) togglePlay()
        writeNow()
    }

    private fun moveTo(frame: Long) {
        playhead = frame.coerceIn(0, view.durationFrames)
        timeline.originSample = view.rate.frameToSample(playhead)
    }

    // --- Editing ---

    fun select(clip: Int) {
        selected = clip
        if (clip == NONE) editingText = false
    }

    fun dismissNotice() {
        notice = null
    }

    /** Sends one command to the core. A refusal becomes a notice and changes nothing. */
    fun run(command: Command, merge: Boolean = false): Int? =
        try {
            session.apply(command, merge).also { changed() }
        } catch (e: EditException) {
            notice = Notice(
                when (e.code) {
                    "locked" -> R.string.error_locked
                    "incompatible" -> R.string.error_incompatible
                    "outsideClip" -> R.string.error_outside_clip
                    else -> R.string.error_other
                },
            )
            null
        }

    fun undo() {
        session.undo()
        changed()
    }

    fun redo() {
        session.redo()
        changed()
    }

    fun toggleQuantize() = run(Command.SetQuantize(!view.quantize))

    fun setTrack(track: Int, flag: TrackFlag, on: Boolean) = run(Command.SetTrack(track, flag, on))

    fun split() {
        run(Command.Split(selected, timeline.originSample))?.let(::select)
    }

    fun nudge(by: Long) = run(Command.Nudge(selected, by))

    fun deleteSelected() {
        run(Command.DeleteClip(selected))
    }

    fun addText(text: String) {
        val clip = run(Command.InsertText(TextStyle(text), null, timeline.originSample)) ?: return
        select(clip)
        editingText = true
        merging = true
    }

    fun editText() {
        editingText = true
        merging = false
    }

    fun closeText() {
        editingText = false
    }

    /** Blank text is not sent: the clip keeps its last words until there are new ones. */
    fun setText(style: TextStyle) {
        if (style.text.isNotBlank() && run(Command.SetText(selected, style), merging) != null) merging = true
    }

    fun changeLength(frames: Long) {
        val clip = selectedClip ?: return
        val rate = view.rate
        val end = rate.frameToSample(rate.sampleToFrame(clip.endSample) + frames)
        if (run(Command.TrimEnd(clip.id, end), merging) != null) merging = true
    }

    /** Adds files one after another from the playhead on. */
    fun addMedia(uris: List<Uri>) {
        viewModelScope.launch {
            var at = timeline.originSample
            for (uri in uris) {
                val asset = library.open(uri)
                if (asset == null) {
                    notice = Notice(R.string.error_unreadable, library.nameOf(uri))
                    continue
                }
                val id = run(Command.AddAsset(asset)) ?: continue
                val clip = run(Command.InsertMedia(id, null, at), merge = true) ?: continue
                select(clip)
                at = view.clip(clip)?.endSample ?: at
                if (library.isFull()) notice = Notice(R.string.files_full)
            }
        }
    }

    /** Hands the project over for export, unless a file it needs is gone. */
    fun export(begin: (ProjectView, String) -> Unit) {
        if (playing) togglePlay()
        viewModelScope.launch {
            checkFiles()
            val used = view.tracks.flatMapTo(mutableSetOf()) { track -> track.clips.mapNotNull { it.asset } }
            if (missing.any { it in used }) notice = Notice(R.string.export_missing) else begin(view, session.save())
        }
    }

    // --- Dragging ---

    /** Whether [clip] may be dragged; explains why when it may not. */
    fun beginDrag(clip: ClipView): Boolean {
        select(clip.id)
        if (view.trackOf(clip.id)?.locked == true) {
            notice = Notice(R.string.error_locked)
            return false
        }
        return true
    }

    fun drag(clip: ClipView, track: Int, at: Long) {
        val landing = session.resolveMove(clip.id, track, at)
        timeline.clipDrag = ClipDrag(clip.id, track, at, landing, clip.endSample - clip.startSample)
    }

    fun drop(commit: Boolean) {
        val drag = timeline.clipDrag ?: return
        timeline.clipDrag = null
        if (commit) run(Command.MoveClip(drag.clip, drag.track, drag.at))
    }

    fun trim(clip: ClipView, end: Boolean, at: Long) {
        val landing = session.resolveTrim(clip.id, end, at) ?: return
        timeline.trim = ClipTrim(clip.id, end, at, landing)
    }

    fun finishTrim(commit: Boolean) {
        val trim = timeline.trim ?: return
        timeline.trim = null
        if (commit) run(if (trim.end) Command.TrimEnd(trim.clip, trim.at) else Command.TrimStart(trim.clip, trim.at))
    }

    fun finishTrackDrag() {
        val drag = timeline.trackDrag ?: return
        timeline.trackDrag = null
        val tracks = view.tracks
        // Rows run top to bottom, the z-order bottom to top.
        if (drag.from != drag.to) run(Command.MoveTrack(tracks[tracks.lastIndex - drag.from].id, tracks.lastIndex - drag.to))
    }

    // --- Placing on the canvas ---

    private var gestureFrom: Placement? = null
    private var gestureX = 0f
    private var gestureY = 0f
    private var gestureScale = 1f

    /** Moves and scales the selected picture; [dx] and [dy] are fractions of the canvas. */
    fun place(dx: Float, dy: Float, zoom: Float) {
        val clip = selectedClip?.takeIf { view.kindOf(it) != Kind.Audio } ?: return
        val from = gestureFrom ?: clip.placement.also {
            gestureFrom = it
            gestureX = 0f
            gestureY = 0f
            gestureScale = 1f
            merging = false
        }
        gestureX += dx
        gestureY += dy
        gestureScale *= zoom
        val placement = Placement(
            from.x + (gestureX * 1000).roundToInt(),
            from.y + (gestureY * 1000).roundToInt(),
            (from.scale * gestureScale).roundToInt(),
        )
        if (run(Command.SetPlacement(clip.id, placement), merging) != null) merging = true
    }

    fun finishPlacing() {
        gestureFrom = null
    }

    // --- Keeping everything in step ---

    private fun changed() {
        engine.setProject(session)
        if (selectedClip == null) select(NONE)
        if (!playing) {
            val before = playhead
            moveTo(playhead)
            if (playhead != before) engine.seek(playhead)
        }
        unsaved = true
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(SAVE_DELAY_MS)
            writeNow()
        }
    }

    private fun writeNow() {
        if (!unsaved) return
        unsaved = false
        save(session.save())
    }

    private suspend fun checkFiles() {
        missing = view.assets.filter { library.isMissing(it) }.mapTo(mutableSetOf()) { it.id }
    }

    override fun onCleared() {
        writeNow()
        engine.release()
        session.close()
    }

    companion object {
        const val NONE = -1
        private const val SAVE_DELAY_MS = 500L
    }
}
