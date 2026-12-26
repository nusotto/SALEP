package app.salep.editor.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Audio positions, and every position that crosses into the core, count samples at this rate. */
const val SAMPLE_RATE = 48_000L

internal val CoreJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    classDiscriminator = "type"
}

@Serializable
data class FrameRate(val num: Int, val den: Int) {
    /** What a timecode counts to before the next second. */
    private val framesPerSecond get() = (num + den - 1) / den

    fun frameToSample(frame: Long): Long = NativeCore.frameToSample(num, den, frame)

    /** The frame that starts nearest to [sample]. */
    fun sampleToFrame(sample: Long): Long = NativeCore.sampleToFrame(num, den, sample)

    /** The frame that is on the screen at [sample]. */
    fun frameUnder(sample: Long): Long = sampleToFrame(sample).let { if (frameToSample(it) > sample) it - 1 else it }

    /** `MM:SS:FF`, with hours in front once there are any. Fractional rates count without drops. */
    fun timecode(frame: Long): String {
        val seconds = frame / framesPerSecond
        val rest = listOf(seconds / 60 % 60, seconds % 60, frame % framesPerSecond)
            .joinToString(":") { it.toString().padStart(2, '0') }
        val hours = seconds / 3600
        return if (hours > 0) "$hours:$rest" else rest
    }

    /** The frame of a timecode typed as up to eight [figures]. They fill it from the right. */
    fun frameAt(figures: String): Long {
        val (frames, seconds, minutes, hours) = figures.padStart(8, '0').chunked(2).map(String::toLong).asReversed()
        return ((hours * 60 + minutes) * 60 + seconds) * framesPerSecond + frames
    }

    companion object {
        val Presets = listOf(
            FrameRate(24_000, 1001), FrameRate(24, 1), FrameRate(25, 1), FrameRate(30_000, 1001),
            FrameRate(30, 1), FrameRate(50, 1), FrameRate(60_000, 1001), FrameRate(60, 1),
        )
    }
}

/** Canvas size for a resolution, given by its short edge, and an aspect ratio. */
fun canvasSize(shortEdge: Int, aspectWidth: Int, aspectHeight: Int): Pair<Int, Int> {
    val packed = NativeCore.dimensions(shortEdge, aspectWidth, aspectHeight)
    return (packed shr 32).toInt() to packed.toInt()
}

@Serializable
enum class Kind {
    @SerialName("video") Video,
    @SerialName("image") Image,
    @SerialName("text") Text,
    @SerialName("audio") Audio,
    ;

    val isPicture get() = this == Video || this == Image

    /** Mirrors the core, to highlight drop targets; the core has the last word. */
    fun accepts(clip: Kind) = this == clip || (isPicture && clip.isPicture)
}

@Serializable
enum class Align {
    @SerialName("start") Start,
    @SerialName("center") Center,
    @SerialName("end") End,
}

@Serializable
enum class TrackFlag {
    @SerialName("visible") Visible,
    @SerialName("locked") Locked,
    @SerialName("muted") Muted,
    @SerialName("subframe") Subframe,
}

/** The ways to pass over from one clip to the next. Directions say where things move. */
@Serializable
enum class TransitionKind {
    @SerialName("crossfade") Crossfade,
    @SerialName("fadeBlack") FadeBlack,
    @SerialName("fadeWhite") FadeWhite,
    @SerialName("blur") Blur,
    @SerialName("pushLeft") PushLeft,
    @SerialName("pushRight") PushRight,
    @SerialName("pushUp") PushUp,
    @SerialName("pushDown") PushDown,
    @SerialName("wipeLeft") WipeLeft,
    @SerialName("wipeRight") WipeRight,
    @SerialName("wipeUp") WipeUp,
    @SerialName("wipeDown") WipeDown,
    @SerialName("circle") Circle,
    @SerialName("clock") Clock,
    @SerialName("door") Door,
    @SerialName("blinds") Blinds,
    @SerialName("zoom") Zoom,
    @SerialName("spin") Spin,
    @SerialName("pixelate") Pixelate,
    @SerialName("dissolve") Dissolve,
    @SerialName("bounce") Bounce,
    @SerialName("jelly") Jelly,
    @SerialName("melt") Melt,
    @SerialName("blink") Blink,
    @SerialName("tumble") Tumble,
    @SerialName("fling") Fling,
    @SerialName("leaf") Leaf,
    @SerialName("twirl") Twirl,
    @SerialName("nail") Nail,
    @SerialName("page") Page,
    @SerialName("fold") Fold,
    @SerialName("shatter") Shatter,
}

/** What to ask for: [len] is in frames. */
@Serializable
data class Transition(val kind: TransitionKind, val len: Long)

/** Colours are ARGB. [size] is in thousandths of the canvas height. */
@Serializable
data class TextStyle(
    val text: String,
    val size: Int = 80,
    val color: Long = 0xFFFFFFFF,
    val background: Long = 0,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val align: Align = Align.Center,
    /** The name of a built-in font; anything else is the device's own. */
    val font: String = "",
    /** How thick a line runs around the letters, in thousandths of their height. */
    val outline: Int = 0,
    val outlineColor: Long = 0,
    /** None with an alpha of zero. */
    val shadow: Long = 0,
)

/** Centre, scale and opacity in thousandths; [rotation] is clockwise, in tenths of a degree. */
@Serializable
data class Placement(
    val x: Int = 500,
    val y: Int = 500,
    val scale: Int = 1000,
    val rotation: Int = 0,
    val opacity: Int = 1000,
)

/** Part of the canvas, in its pixels. It is turned around its middle, clockwise by [turn] degrees. */
data class CanvasBox(val left: Float, val top: Float, val width: Float, val height: Float, val turn: Float)

/** [volume] is in thousandths of how loud the file is, the fades in samples of the timeline. */
@Serializable
data class Sound(val volume: Int = 1000, val fadeIn: Long = 0, val fadeOut: Long = 0)

/** What is cut off each side of the upright picture, in thousandths. */
@Serializable
data class Crop(val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0)

/** The ways for a clip to come or go. Directions say where it moves, and so does size. */
@Serializable
enum class MoveKind {
    @SerialName("fade") Fade,
    @SerialName("rise") Rise,
    @SerialName("drop") Drop,
    @SerialName("slideLeft") SlideLeft,
    @SerialName("slideRight") SlideRight,
    @SerialName("grow") Grow,
    @SerialName("shrink") Shrink,
    @SerialName("spin") Spin,
    @SerialName("pop") Pop,
    @SerialName("type") Type,
}

/** What a clip can do over and over while it is there. */
@Serializable
enum class CycleKind {
    @SerialName("pulse") Pulse,
    @SerialName("swing") Swing,
    @SerialName("shake") Shake,
    @SerialName("float") Float,
    @SerialName("blink") Blink,
    @SerialName("turn") Turn,
}

/** [len] is in frames. */
@Serializable
data class Move(val kind: MoveKind, val len: Long)

/** One round takes [len] frames and begins [from] frames into it. */
@Serializable
data class Cycle(val kind: CycleKind, val len: Long, val from: Long = 0)

@Serializable
data class Motion(val enter: Move? = null, val leave: Move? = null, val cycle: Cycle? = null)

@Serializable
data class Asset(
    val id: Int = 0,
    val kind: Kind,
    val uri: String,
    val name: String,
    val durationUs: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val rotation: Int = 0,
    val hasAudio: Boolean = false,
) {
    /** Width and height as it is to be seen. */
    val upright: Pair<Int, Int>
        get() = (width.coerceAtLeast(1) to height.coerceAtLeast(1)).let { if (rotation % 180 == 90) it.second to it.first else it }
}

@Serializable
data class Composition(val width: Int, val height: Int, val rate: FrameRate)

@Serializable
sealed interface Command {
    @Serializable @SerialName("updateComposition")
    data class UpdateComposition(val composition: Composition) : Command

    @Serializable @SerialName("setQuantize")
    data class SetQuantize(val on: Boolean) : Command

    /** Whether the main track closes its gaps and takes the other clips along. */
    @Serializable @SerialName("setMagnet")
    data class SetMagnet(val on: Boolean) : Command

    @Serializable @SerialName("addTrack")
    data class AddTrack(val kind: Kind) : Command

    @Serializable @SerialName("removeTrack")
    data class RemoveTrack(val track: Int) : Command

    @Serializable @SerialName("moveTrack")
    data class MoveTrack(val track: Int, val to: Int) : Command

    @Serializable @SerialName("setTrack")
    data class SetTrack(val track: Int, val flag: TrackFlag, val on: Boolean) : Command

    /** Blank for a track that goes by its label again. */
    @Serializable @SerialName("renameTrack")
    data class RenameTrack(val track: Int, val name: String) : Command

    @Serializable @SerialName("addAsset")
    data class AddAsset(val asset: Asset) : Command

    /** With [over] pictures go on a layer above the main track instead of on it. */
    @Serializable @SerialName("insertMedia")
    data class InsertMedia(val asset: Int, val track: Int?, val at: Long, val over: Boolean = false) : Command

    @Serializable @SerialName("insertText")
    data class InsertText(val style: TextStyle, val track: Int?, val at: Long) : Command

    @Serializable @SerialName("moveClip")
    data class MoveClip(val clip: Int, val track: Int, val at: Long) : Command

    /** Moves a clip to a track of its own, which goes in at [to] of the z-order. */
    @Serializable @SerialName("liftClip")
    data class LiftClip(val clip: Int, val to: Int, val at: Long) : Command

    @Serializable @SerialName("trimStart")
    data class TrimStart(val clip: Int, val at: Long) : Command

    @Serializable @SerialName("trimEnd")
    data class TrimEnd(val clip: Int, val at: Long) : Command

    @Serializable @SerialName("split")
    data class Split(val clip: Int, val at: Long) : Command

    @Serializable @SerialName("nudge")
    data class Nudge(val clip: Int, val by: Long) : Command

    @Serializable @SerialName("deleteClip")
    data class DeleteClip(val clip: Int) : Command

    @Serializable @SerialName("setText")
    data class SetText(val clip: Int, val style: TextStyle) : Command

    /** Once the clip has keys, this makes or changes the one at [at]. */
    @Serializable @SerialName("setPlacement")
    data class SetPlacement(val clip: Int, val placement: Placement, val at: Long) : Command

    /** Holds on to where the clip is at [at], or lets go of that again. */
    @Serializable @SerialName("setKey")
    data class SetKey(val clip: Int, val at: Long, val on: Boolean) : Command

    @Serializable @SerialName("setMotion")
    data class SetMotion(val clip: Int, val motion: Motion) : Command

    @Serializable @SerialName("setCrop")
    data class SetCrop(val clip: Int, val crop: Crop) : Command

    @Serializable @SerialName("setMirror")
    data class SetMirror(val clip: Int, val on: Boolean) : Command

    @Serializable @SerialName("setSound")
    data class SetSound(val clip: Int, val sound: Sound) : Command

    /** Puts the sound of a video on a track for sound and leaves the video silent. */
    @Serializable @SerialName("detachSound")
    data class DetachSound(val clip: Int) : Command

    /** [speed] is in thousandths. */
    @Serializable @SerialName("setSpeed")
    data class SetSpeed(val clip: Int, val speed: Int) : Command

    /** Puts a still of the picture at [at] in between. */
    @Serializable @SerialName("freeze")
    data class Freeze(val clip: Int, val at: Long) : Command

    @Serializable @SerialName("duplicate")
    data class Duplicate(val clip: Int) : Command

    /** How the picture passes over to [clip] from the one before; null for a plain cut. */
    @Serializable @SerialName("setTransition")
    data class SetTransition(val clip: Int, val transition: Transition?) : Command

    /** The same for every cut on [track]. */
    @Serializable @SerialName("setTransitions")
    data class SetTransitions(val track: Int, val transition: Transition?) : Command
}

@Serializable
data class ProjectView(
    val name: String,
    val width: Int,
    val height: Int,
    val rate: FrameRate,
    val quantize: Boolean,
    val magnet: Boolean,
    val canUndo: Boolean,
    val canRedo: Boolean,
    val durationFrames: Long,
    /** Whether there is anything to hear. */
    val hasSound: Boolean,
    val assets: List<Asset>,
    /** Bottom to top: the index is the z-order. */
    val tracks: List<TrackView>,
) {
    fun clip(id: Int): ClipView? = tracks.firstNotNullOfOrNull { t -> t.clips.find { it.id == id } }

    fun trackOf(clip: Int): TrackView? = tracks.find { t -> t.clips.any { it.id == clip } }

    /** The clips at whose start [clip] touches another one, which are itself and the next. */
    fun cutsOf(clip: Int): List<ClipView> {
        val clips = trackOf(clip)?.clips ?: return emptyList()
        val at = clips.indexOfFirst { it.id == clip }
        return listOfNotNull(clips[at], clips.getOrNull(at + 1)).filter { it.cut != null }
    }

    fun asset(id: Int?): Asset? = assets.find { it.id == id }

    fun kindOf(clip: ClipView): Kind = asset(clip.asset)?.kind ?: Kind.Text

    /** Whether the clip can be heard at all, however loud it is set. Stills are silent. */
    fun hasSound(clip: ClipView): Boolean =
        clip.speed > 0 && asset(clip.asset).let { it != null && (it.kind == Kind.Audio || it.kind == Kind.Video && it.hasAudio) }
}

/**
 * The same as this, with everything that is as it was in [old] taken from there. The screen tells
 * by that what it can leave alone.
 */
internal fun ProjectView.keeping(old: ProjectView): ProjectView = copy(
    assets = assets.keeping(old.assets, Asset::id) { new, before -> if (new == before) before else new },
    tracks = tracks.keeping(old.tracks, TrackView::id) { new, before ->
        val clips = new.clips.keeping(before.clips, ClipView::id) { clip, was -> if (clip == was) was else clip }
        new.copy(clips = clips).let { if (it == before) before else it }
    },
)

private fun <T> List<T>.keeping(old: List<T>, id: (T) -> Int, keep: (new: T, before: T) -> T): List<T> {
    val before = old.associateBy(id)
    val kept = map { new -> before[id(new)]?.let { keep(new, it) } ?: new }
    return if (kept.size == old.size && kept.indices.all { kept[it] === old[it] }) old else kept
}

@Serializable
data class TrackView(
    val id: Int,
    val kind: Kind,
    val number: Int,
    /** What the person calls it, or empty. */
    val name: String,
    val visible: Boolean,
    val locked: Boolean,
    val muted: Boolean,
    val subframe: Boolean,
    /** Holds its clips together while the magnet is on. */
    val main: Boolean,
    /** Whether any of its clips can be heard while it is not muted. */
    val hasSound: Boolean,
    val sampleAccurate: Boolean,
    val clips: List<ClipView>,
)

@Serializable
data class ClipView(
    val id: Int,
    val startSample: Long,
    val endSample: Long,
    val asset: Int? = null,
    val style: TextStyle? = null,
    val placement: Placement,
    /** Samples on the timeline at which the clip is held to a place. */
    val keys: List<Long> = emptyList(),
    val motion: Motion = Motion(),
    val crop: Crop = Crop(),
    val mirror: Boolean = false,
    val sound: Sound = Sound(),
    /** In thousandths; a still picture of a video has 0. */
    val speed: Int = 1000,
    /** Where in its file it begins. */
    val sourceUs: Long = 0,
    /** The cut to the clip before, if the two touch and are to be seen. */
    val cut: CutView? = null,
) {
    /** The moment of its file that is to be seen at [sample] of the timeline. */
    fun sourceUsAt(sample: Long): Long = (sourceUs + (sample - startSample) * speed * 1000 / SAMPLE_RATE).coerceAtLeast(0)
}

/** A transition can last up to [longest] frames here. */
@Serializable
data class CutView(val longest: Long, val transition: PlayedTransition? = null)

/** A transition as it plays, which is shorter than asked for between short clips. */
@Serializable
data class PlayedTransition(val kind: TransitionKind, val len: Long, val startSample: Long, val endSample: Long)
