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
)

/** Centre and scale on the canvas, in thousandths. */
@Serializable
data class Placement(val x: Int = 500, val y: Int = 500, val scale: Int = 1000)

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
)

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

    @Serializable @SerialName("addAsset")
    data class AddAsset(val asset: Asset) : Command

    /** With [over] pictures go on a layer above the main track instead of on it. */
    @Serializable @SerialName("insertMedia")
    data class InsertMedia(val asset: Int, val track: Int?, val at: Long, val over: Boolean = false) : Command

    @Serializable @SerialName("insertText")
    data class InsertText(val style: TextStyle, val track: Int?, val at: Long) : Command

    @Serializable @SerialName("moveClip")
    data class MoveClip(val clip: Int, val track: Int, val at: Long) : Command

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

    @Serializable @SerialName("setPlacement")
    data class SetPlacement(val clip: Int, val placement: Placement) : Command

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
}

@Serializable
data class TrackView(
    val id: Int,
    val kind: Kind,
    val number: Int,
    val visible: Boolean,
    val locked: Boolean,
    val muted: Boolean,
    val subframe: Boolean,
    /** Holds its clips together while the magnet is on. */
    val main: Boolean,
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
    /** In thousandths; a still picture of a video has 0. */
    val speed: Int = 1000,
    /** The cut to the clip before, if the two touch and are to be seen. */
    val cut: CutView? = null,
)

/** A transition can last up to [longest] frames here. */
@Serializable
data class CutView(val longest: Long, val transition: PlayedTransition? = null)

/** A transition as it plays, which is shorter than asked for between short clips. */
@Serializable
data class PlayedTransition(val kind: TransitionKind, val len: Long, val startSample: Long, val endSample: Long)
