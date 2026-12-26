package app.salep.editor.ui.editor

import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import android.view.Surface
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.salep.editor.R
import app.salep.editor.core.Asset
import app.salep.editor.core.CanvasBox
import app.salep.editor.core.ClipView
import app.salep.editor.core.Command
import app.salep.editor.core.Composition
import app.salep.editor.core.Crop
import app.salep.editor.core.Cycle
import app.salep.editor.core.CycleKind
import app.salep.editor.core.EditException
import app.salep.editor.core.EditorSession
import app.salep.editor.core.Motion
import app.salep.editor.core.Move
import app.salep.editor.core.MoveKind
import app.salep.editor.core.Placement
import app.salep.editor.core.ProjectView
import app.salep.editor.core.SAMPLE_RATE
import app.salep.editor.core.Sound
import app.salep.editor.core.TextStyle
import app.salep.editor.core.TrackFlag
import app.salep.editor.core.TrackView
import app.salep.editor.core.Transition
import app.salep.editor.core.TransitionKind
import app.salep.editor.media.MediaLibrary
import app.salep.editor.media.PreviewEngine
import app.salep.editor.media.measureText
import java.io.IOException
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Something to tell the person, with an optional name to fill in. */
data class Notice(@param:StringRes val text: Int, val name: String = "")

@Stable
class EditorViewModel(
    val session: EditorSession,
    private val engine: PreviewEngine,
    private val library: MediaLibrary,
    /** Writes the project, or throws an [IOException]. Called from any thread, once at a time. */
    private val save: (String) -> Unit,
) : ViewModel() {
    val state: StateFlow<ProjectView> = session.state
    val timeline = TimelineState()

    /** While an export needs the decoders. */
    private var resting by mutableStateOf(false)

    /** While the playhead is taken from place to place, and until it has come to rest. */
    private var scrubbing by mutableStateOf(false)
    private var coming: Job? = null
    internal val art = ClipArt(library, viewModelScope) { playing || resting || scrubbing }

    /** What kind of film to make of it. */
    var film by mutableStateOf(FilmChoice())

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
    /** What to set for the selected clip, in place of the timeline. */
    var panel by mutableStateOf<Panel?>(null)
        private set
    /** Counts how often undo or redo brought back another state, which text fields then show. */
    var restored by mutableIntStateOf(0)
        private set
    /** The clip that a transition is being picked for, or [NONE]. */
    var editedCut by mutableIntStateOf(NONE)
        private set
    var notice by mutableStateOf<Notice?>(null)
        private set
    var missing by mutableStateOf(emptySet<Int>())
        private set

    private val view get() = state.value
    private var saveJob: Job? = null

    /** Counts the changes. Those up to [written] are on the disk. */
    private var changes by mutableIntStateOf(0)
    @Volatile private var written = 0

    /** Held by whoever writes. */
    private val pen = Any()

    /** Whether the next change continues the gesture or edit in progress. */
    private var merging = false

    /** Where playing ends early, when it is only for a look at a transition. */
    private var stopAt: Long? = null

    init {
        engine.setProject(session)
        viewModelScope.launch { checkFiles() }
    }

    val selectedClip: ClipView? get() = view.clip(selected)

    /** The tracks as the timeline has them, from top to bottom. */
    val rows: List<TrackView> get() = view.tracks.asReversed()

    // --- Playback ---

    fun seek(frame: Long) {
        if (playing) {
            engine.pause()
            playing = false
        }
        typingTime = false
        stopAt = null
        moveTo(frame)
        engine.seek(playhead)
        // The preview needs the decoders for itself now, or it would fall behind the finger.
        scrubbing = true
        coming?.cancel()
        coming = viewModelScope.launch {
            delay(COME_TO_REST_MS)
            scrubbing = false
        }
    }

    /**
     * Moves the playhead to the frame under a finger, [x] pixels from the left of the lanes, or to
     * a cut beside it. Returns whether it was a cut.
     */
    fun goTo(x: Float): Boolean {
        val sample = timeline.sampleAt(x)
        val cut = cutNear(sample)
        timeline.glide { seek(if (cut != null) view.rate.sampleToFrame(cut) else view.rate.frameUnder(sample)) }
        return cut != null
    }

    /** A cut, or a key of the selected clip, that is close enough to [sample] to hold on to. */
    fun cutNear(sample: Long): Long? = timeline.cutNear(sample, view, selectedClip?.keys.orEmpty())

    fun togglePlay() {
        if (playing) {
            // Seeking to where it got to keeps picture and playhead on the same frame.
            seek(engine.frame)
        } else if (view.durationFrames > 0) {
            if (playhead >= view.durationFrames) seek(0)
            play()
        }
    }

    private fun play() {
        typingTime = false
        engine.play()
        playing = true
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
        if (!playing) stopAt = null
        stopAt?.let { if (playhead >= it) seek(it) }
    }

    fun setSurface(surface: Surface?, width: Int, height: Int) = engine.setSurface(surface, width, height)

    fun rest(on: Boolean) {
        resting = on
        engine.rest(on)
    }

    /** Leaving the screen: stop, and write what is not written yet. Returns whether that worked. */
    fun pauseAndSave(): Boolean {
        if (playing) togglePlay()
        return writeNow()
    }

    private fun moveTo(frame: Long) {
        playhead = frame.coerceIn(0, view.durationFrames)
        timeline.originSample = view.rate.frameToSample(playhead)
    }

    // --- Editing ---

    fun select(clip: Int) {
        selected = clip
        if (panel?.fits(view, selectedClip) == false) closePanel()
    }

    /** Opens [panel] for the selected clip. */
    fun open(panel: Panel) {
        if (view.trackOf(selected)?.locked == true) {
            notice = Notice(R.string.error_locked)
            return
        }
        this.panel = panel
        settle()
    }

    fun closePanel() {
        panel = null
    }

    /** The finger is gone: the next change is a step of its own. */
    fun settle() {
        merging = false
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
                    "full" -> R.string.error_full
                    else -> R.string.error_other
                },
            )
            null
        }

    fun undo() {
        session.undo()
        restored++
        changed()
    }

    fun redo() {
        session.redo()
        restored++
        changed()
    }

    /** Like [run], but joins what came before it until things [settle]. */
    private fun merge(command: Command) {
        if (run(command, merging) != null) merging = true
    }

    fun toggleQuantize() {
        run(Command.SetQuantize(!view.quantize))
        notice = Notice(if (view.quantize) R.string.quantize_on else R.string.quantize_off)
    }

    fun toggleMagnet() {
        run(Command.SetMagnet(!view.magnet))
        notice = Notice(if (view.magnet) R.string.magnet_on else R.string.magnet_off)
    }

    /** Gives the canvas another size. What lies on it is fitted anew. */
    fun setCanvas(width: Int, height: Int) {
        if (width != view.width || height != view.height) run(Command.UpdateComposition(Composition(width, height, view.rate)))
    }

    fun setTrack(track: Int, flag: TrackFlag, on: Boolean) = run(Command.SetTrack(track, flag, on))

    fun renameTrack(track: Int, name: String) = run(Command.RenameTrack(track, name))

    /** Moves a track up in the z-order by so many places, or down. */
    fun raiseTrack(track: Int, by: Int) {
        val to = view.tracks.indexOfFirst { it.id == track } + by
        if (to in view.tracks.indices) run(Command.MoveTrack(track, to))
    }

    /** Deletes a track, and says so if clips go with it. [label] is what it is called on the screen. */
    fun removeTrack(track: TrackView, label: String) {
        run(Command.RemoveTrack(track.id))
        if (track.clips.isNotEmpty() && view.tracks.none { it.id == track.id }) notice = Notice(R.string.track_deleted, label)
    }

    fun split() {
        run(Command.Split(selected, timeline.originSample))?.let(::select)
    }

    fun nudge(by: Long) = run(Command.Nudge(selected, by))

    fun deleteSelected() {
        run(Command.DeleteClip(selected))
    }

    fun duplicate() {
        run(Command.Duplicate(selected))?.let(::select)
    }

    /** Holds the picture at the playhead for a while. */
    fun freeze() {
        run(Command.Freeze(selected, timeline.originSample))?.let(::select)
    }

    fun detachSound() {
        run(Command.DetachSound(selected))?.let(::select)
    }

    fun setSpeed(speed: Int) = run(Command.SetSpeed(selected, speed))

    fun setSound(sound: Sound) = merge(Command.SetSound(selected, sound))

    fun addText(text: String) {
        val clip = run(Command.InsertText(TextStyle(text), null, timeline.originSample)) ?: return
        select(clip)
        open(Panel.Text)
        // What is typed now belongs to the new text.
        merging = true
    }

    /** Puts a sticker on the picture at the playhead. */
    fun addSticker(sticker: String) {
        run(Command.InsertText(TextStyle(sticker, size = STICKER_SIZE), null, timeline.originSample))?.let(::select)
    }

    /** Blank text is not sent: the clip keeps its last words until there are new ones. */
    fun setText(style: TextStyle) {
        if (style.text.isNotBlank()) merge(Command.SetText(selected, style))
    }

    fun changeLength(frames: Long) {
        val clip = selectedClip ?: return
        val rate = view.rate
        val end = rate.frameToSample(rate.sampleToFrame(clip.endSample) + frames)
        merge(Command.TrimEnd(clip.id, end))
    }

    // --- Coming, going and moving about ---

    private fun setMotion(edit: Motion.() -> Motion) {
        val clip = selectedClip ?: return
        val motion = clip.motion.edit()
        if (motion != clip.motion) run(Command.SetMotion(clip.id, motion))
    }

    /** Lets the clip come or go in some way, or not at all, and shows what that looks like. */
    fun setMove(part: Part, kind: MoveKind?) {
        setMotion {
            val now = if (part == Part.Enter) enter else leave
            val chosen = now?.takeIf { it.len != usualLength(it.kind) }?.len
            val next = if (kind == now?.kind) now else kind?.let { Move(it, chosen ?: usualLength(it)) }
            if (part == Part.Enter) copy(enter = next) else copy(leave = next)
        }
        playMotion(part)
    }

    fun setCycle(kind: CycleKind?) {
        setMotion { if (kind == cycle?.kind) this else copy(cycle = kind?.let { Cycle(it, usualLength(it)) }) }
        playMotion(Part.Cycle)
    }

    private fun usualLength(kind: MoveKind): Long {
        val letters = selectedClip?.style?.text?.length ?: 0
        val samples = if (kind == MoveKind.Type) (letters * SAMPLE_RATE / 15).coerceIn(SAMPLE_RATE / 2, 3 * SAMPLE_RATE) else SAMPLE_RATE / 2
        return view.rate.sampleToFrame(samples)
    }

    private fun usualLength(kind: CycleKind) = view.rate.sampleToFrame(
        when (kind) {
            CycleKind.Shake -> SAMPLE_RATE / 2
            CycleKind.Pulse, CycleKind.Swing, CycleKind.Blink -> SAMPLE_RATE
            CycleKind.Float -> 2 * SAMPLE_RATE
            CycleKind.Turn -> 4 * SAMPLE_RATE
        },
    )

    /** Changes how many frames it takes, all in one step until [finishMotion]. */
    fun stretchMotion(part: Part, len: Long) {
        val clip = selectedClip ?: return
        val now = clip.motion
        if (now.len(part) == null || now.len(part) == len) return
        val next = when (part) {
            Part.Enter -> now.copy(enter = now.enter?.copy(len = len))
            Part.Leave -> now.copy(leave = now.leave?.copy(len = len))
            Part.Cycle -> now.copy(cycle = now.cycle?.copy(len = len))
        }
        merge(Command.SetMotion(clip.id, next))
    }

    fun finishMotion(part: Part) {
        settle()
        playMotion(part)
    }

    /** Plays the part of the clip in which something moves, and stops while the clip is still there. */
    private fun playMotion(part: Part) {
        val clip = selectedClip ?: return
        val len = clip.motion.len(part) ?: return
        val rate = view.rate
        val (start, end) = rate.sampleToFrame(clip.startSample) to rate.sampleToFrame(clip.endSample)
        val around = rate.sampleToFrame(SAMPLE_RATE / 2)
        val (from, to) = when (part) {
            Part.Enter -> start to start + len + around
            Part.Leave -> end - len - around to end
            Part.Cycle -> (if (playhead >= start && playhead + len < end) playhead else start).let { it to it + maxOf(len, 2 * around) }
        }
        seek(from.coerceAtLeast(start))
        play()
        stopAt = to.coerceAtMost(end - 1)
    }

    // --- Transitions ---

    /** Opens the transitions for the cut before [clip], and goes there. */
    fun editCut(clip: Int) {
        val at = view.clip(clip)?.takeIf { it.cut != null } ?: return
        if (view.trackOf(clip)?.locked == true) {
            notice = Notice(R.string.error_locked)
            return
        }
        select(NONE)
        seek(view.rate.sampleToFrame(at.startSample))
        editedCut = clip
        settle()
    }

    /** Opens the transitions for the end of the selected clip that is nearer to the playhead. */
    fun editNearestCut() {
        val cuts = view.cutsOf(selected)
        cuts.minByOrNull { abs(it.startSample - timeline.originSample) }?.let { editCut(it.id) }
    }

    fun closeCut() {
        editedCut = NONE
    }

    /** Puts a transition on the open cut, or takes it away, and shows what that looks like. */
    fun setTransition(kind: TransitionKind?) {
        val cut = view.clip(editedCut)?.cut
        val now = cut?.transition
        if (kind != now?.kind) {
            val chosen = now?.len?.takeIf { it != usualLength(now.kind).coerceAtMost(cut.longest) }
            run(Command.SetTransition(editedCut, kind?.let { Transition(it, chosen ?: usualLength(it)) }))
        }
        playTransition()
    }

    private fun usualLength(kind: TransitionKind) = view.rate.sampleToFrame(if (kind in Things) SAMPLE_RATE else SAMPLE_RATE / 2)

    /** Changes how many frames the transition lasts, all in one step until [finishStretching]. */
    fun stretchTransition(len: Long) {
        val now = view.clip(editedCut)?.cut?.transition ?: return
        if (len != now.len) merge(Command.SetTransition(editedCut, Transition(now.kind, len)))
    }

    fun finishStretching() {
        settle()
        playTransition()
    }

    /** Gives every cut on the track what the open one has. */
    fun setTransitionEverywhere() {
        val track = view.trackOf(editedCut) ?: return
        val now = view.clip(editedCut)?.cut?.transition
        run(Command.SetTransitions(track.id, now?.let { Transition(it.kind, it.len) })) ?: return
        notice = Notice(R.string.transition_everywhere_done, "${track.clips.count { it.cut != null }}")
    }

    /** Plays from a little before the transition until a little after it. */
    fun playTransition() {
        val transition = view.clip(editedCut)?.cut?.transition ?: return
        val rate = view.rate
        val around = rate.sampleToFrame(SAMPLE_RATE / 2)
        seek(rate.sampleToFrame(transition.startSample) - around)
        play()
        stopAt = rate.sampleToFrame(transition.endSample) + around
    }

    /** Adds files one after another from the playhead on, with [over] on a layer of their own. */
    fun addMedia(uris: List<Uri>, over: Boolean = false) {
        viewModelScope.launch {
            var at = timeline.originSample
            for (uri in uris) {
                val asset = library.open(uri)
                if (asset == null) {
                    notice = Notice(R.string.error_unreadable, library.nameOf(uri))
                    continue
                }
                val id = run(Command.AddAsset(asset)) ?: continue
                val aside = asset.kind.isPicture && !over && view.tracks.any { it.main && it.locked }
                val clip = run(Command.InsertMedia(id, null, at, over), merge = true) ?: continue
                select(clip)
                at = view.clip(clip)?.endSample ?: at
                if (aside) notice = Notice(R.string.main_locked)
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

    fun drag(clip: ClipView, spot: Spot, at: Long) {
        val landing = when (spot) {
            is Spot.On -> session.resolveMove(clip.id, spot.track, at)
            is Spot.Between -> session.resolveLift(clip.id, depth(spot), at)
        }
        timeline.clipDrag = ClipDrag(clip.id, spot, at, landing, clip.endSample - clip.startSample)
    }

    /** Rows run top to bottom, the z-order bottom to top. */
    private fun depth(spot: Spot.Between) = view.tracks.size - spot.rows

    fun drop(commit: Boolean) {
        val drag = timeline.clipDrag ?: return
        timeline.clipDrag = null
        if (!commit) return
        run(
            when (val spot = drag.spot) {
                is Spot.On -> Command.MoveClip(drag.clip, spot.track, drag.at)
                is Spot.Between -> Command.LiftClip(drag.clip, depth(spot), drag.at)
            },
        )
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

    private var grip: Grip? = null

    /** What the picture under the finger holds on to. */
    var holds by mutableStateOf(emptySet<Hold>())
        private set

    private val textSizes = LruCache<Triple<TextStyle, Int, Int>, Pair<Int, Int>>(TEXTS)

    /** How much of the canvas a title takes. It is asked for with every step, and setting text takes a while. */
    internal fun textSize(style: TextStyle): Pair<Int, Int>? {
        val key = Triple(style, view.width, view.height)
        return textSizes.get(key) ?: measureText(style, view.width, view.height)?.also { textSizes.put(key, it) }
    }

    /** What [clip] covers of the canvas at the playhead, or null if it is not to be seen there. */
    fun boxOf(clip: ClipView): CanvasBox? {
        // Read for whoever shows this: a key that only gets another place leaves the view as it was.
        changes
        val at = timeline.originSample
        if (view.trackOf(clip.id)?.visible != true || at !in clip.startSample until clip.endSample) return null
        val (width, height) = clip.style?.let(::textSize) ?: (0 to 0)
        return session.outline(clip.id, at, width, height)
    }

    /** The topmost clip that shows at ([x], [y]) on the canvas. Locked ones are out of the way of others. */
    private fun clipAt(x: Float, y: Float): ClipView? =
        view.tracks.asReversed().sortedBy { it.locked }
            .firstNotNullOfOrNull { track -> track.clips.find { boxOf(it)?.holds(Offset(x, y)) == true } }

    /** Selects what shows at ([x], [y]) on the canvas. Once more on a title opens it. */
    fun tapAt(x: Float, y: Float) {
        if (playing) togglePlay()
        val clip = clipAt(x, y)
        if (clip?.style != null && clip.id == selected) open(Panel.Text) else select(clip?.id ?: NONE)
    }

    /**
     * Takes hold of the selected picture, or else of what shows at ([x], [y]) on the canvas.
     * Returns whether there is anything that can be moved.
     */
    fun grab(x: Float, y: Float): Boolean {
        if (playing) togglePlay()
        val clip = selectedClip?.takeIf { boxOf(it) != null } ?: clipAt(x, y) ?: return false
        if (!beginDrag(clip)) return false
        grip = Grip(clip.id, placementOf(clip))
        settle()
        return true
    }

    /**
     * Moves what is held by fractions of the canvas, zooms and turns it, clockwise and in degrees.
     * Returns whether it has just caught on something.
     */
    fun place(dx: Float, dy: Float, zoom: Float = 1f, turn: Float = 0f): Boolean {
        val grip = grip ?: return false
        val before = grip.holds
        merge(Command.SetPlacement(grip.clip, grip.move(dx, dy, zoom, turn), timeline.originSample))
        holds = grip.holds
        return (grip.holds - before).isNotEmpty()
    }

    fun letGo() {
        grip = null
        holds = emptySet()
        settle()
    }

    /** Where [clip] was put for the moment at the playhead. */
    fun placementOf(clip: ClipView): Placement {
        // As in [boxOf].
        changes
        return session.placementAt(clip.id, timeline.originSample) ?: clip.placement
    }

    fun setPlacement(placement: Placement) = merge(Command.SetPlacement(selected, placement, timeline.originSample))

    fun resetPlacement() {
        val clip = selectedClip ?: return
        settle()
        if (placementOf(clip) != Placement()) setPlacement(Placement())
        if (clip.mirror) merge(Command.SetMirror(clip.id, false))
        settle()
    }

    /** Puts the picture in the middle, just large enough to be seen whole or to leave nothing bare. */
    fun fit(cover: Boolean) {
        val clip = selectedClip ?: return
        val box = session.outline(clip.id, timeline.originSample) ?: return
        val now = placementOf(clip)
        val angle = Math.toRadians(now.rotation / 10.0)
        val (c, s) = abs(cos(angle)) to abs(sin(angle))
        val (width, height) = view.width to view.height
        val scale = now.scale * if (cover) {
            maxOf((width * c + height * s) / box.width, (width * s + height * c) / box.height)
        } else {
            minOf(width / (box.width * c + box.height * s), height / (box.width * s + box.height * c))
        }
        // Rather a hair too small, or too large, than the other way round.
        val rounded = if (cover) ceil(scale - 0.01) else floor(scale + 0.01)
        settle()
        setPlacement(now.copy(x = MIDDLE, y = MIDDLE, scale = rounded.toInt()))
        settle()
    }

    fun mirror(on: Boolean) = run(Command.SetMirror(selected, on))

    fun setCrop(crop: Crop) = merge(Command.SetCrop(selected, crop))

    /** The very frame of a file that is being cropped. */
    suspend fun still(asset: Asset, us: Long): Bitmap? = library.still(asset, us, STILL_HEIGHT, exact = true)

    /** Whether the playhead is on a key of [clip]. */
    fun isOnKey(clip: ClipView): Boolean = clip.keys.any { view.rate.sampleToFrame(it) == playhead }

    fun toggleKey() {
        val clip = selectedClip ?: return
        run(Command.SetKey(clip.id, timeline.originSample, !isOnKey(clip)))
    }

    fun seekTo(sample: Long) = seek(view.rate.sampleToFrame(sample))

    // --- Keeping everything in step ---

    private fun changed() {
        engine.setProject(session)
        select(if (selectedClip == null) NONE else selected)
        if (view.clip(editedCut)?.cut == null) closeCut()
        if (!playing) {
            val before = playhead
            moveTo(playhead)
            if (playhead != before) engine.seek(playhead)
        }
        changes++
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(SAVE_DELAY_MS)
            val (text, change) = session.save() to changes
            try {
                // A disk can take its time, and the screen has none to spare.
                withContext(Dispatchers.IO) { write(text, change) }
            } catch (_: IOException) {
                notice = Notice(R.string.save_failed)
            }
        }
    }

    /**
     * Returns whether everything is on the disk now. What could not be written is tried again
     * after the next edit and when leaving. Waits for the disk, as there may be no later.
     */
    private fun writeNow(): Boolean {
        if (written == changes) return true
        try {
            write(session.save(), changes)
        } catch (_: IOException) {
            notice = Notice(R.string.save_failed)
            return false
        }
        return true
    }

    /** Writes the project as of [change], one at a time and never over a later one. From any thread. */
    private fun write(text: String, change: Int) = synchronized(pen) {
        if (change > written) {
            save(text)
            written = change
        }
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
        private const val COME_TO_REST_MS = 250L
        private const val STILL_HEIGHT = 720

        /** So many titles are measured once and for all. */
        private const val TEXTS = 64

        /** In thousandths of the canvas height. */
        private const val STICKER_SIZE = 250
    }
}
