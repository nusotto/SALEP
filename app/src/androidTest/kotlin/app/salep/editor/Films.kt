package app.salep.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import app.salep.editor.core.Asset
import app.salep.editor.core.Command
import app.salep.editor.core.EditorSession
import app.salep.editor.core.FrameRate
import app.salep.editor.core.Transition
import app.salep.editor.core.TransitionKind
import app.salep.editor.media.DeviceLibrary
import app.salep.editor.media.EngineHost
import app.salep.editor.media.FilmSettings
import app.salep.editor.media.NativeMedia
import java.io.File
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue

val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

/** Runs a command as `adb shell` would. */
fun shell(command: String): String {
    val out = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    return ParcelFileDescriptor.AutoCloseInputStream(out).use { it.readBytes().decodeToString() }
}

/** Copies a test file to where the app can open it. */
fun file(name: String, copy: String = name): Uri {
    val to = File(context.cacheDir, copy)
    InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { from ->
        to.outputStream().use { from.copyTo(it) }
    }
    return Uri.fromFile(to)
}

fun open(name: String, copy: String = name): Asset {
    val asset = runBlocking { DeviceLibrary(context).open(file(name, copy)) }
    assertNotNull("$name can be read", asset)
    return asset!!
}

/** With a free timeline. */
fun project(width: Int, height: Int, rate: FrameRate) =
    EditorSession.create("test", width, height, rate).apply { apply(Command.SetMagnet(false)) }

/** Adds a file to the project, or a [copy] of it, and puts it at a frame. Returns the clip. */
fun EditorSession.put(name: String, frame: Long, copy: String = name): Int {
    val asset = apply(Command.AddAsset(open(name, copy)))!!
    return apply(Command.InsertMedia(asset, null, rate.frameToSample(frame)))!!
}

/** As a film like the project itself, unless [film] says otherwise. */
fun EditorSession.export(film: FilmSettings = FilmSettings(state.value)): File {
    val out = File(context.cacheDir, "film.mp4").apply { delete() }
    val mode = ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE
    val fd = ParcelFileDescriptor.open(out, mode).detachFd()
    val mime = MediaFormat.MIMETYPE_VIDEO_AVC
    val codec = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        .findEncoderForFormat(MediaFormat.createVideoFormat(mime, film.width, film.height))!!
    val seen = mutableListOf<Long>()
    var all = 0L
    val finished = NativeMedia.export(
        EngineHost(context), save(), fd, codec, mime, film.width, film.height, film.rate.num, film.rate.den, 4_000_000,
    ) { done, total ->
        seen += done
        all = total
        true
    }
    assertTrue(finished)
    assertTrue("progress counts every frame", seen == (0..all).toList())
    return out
}

/**
 * One clip whose middle is cut out, so that both sides of the cut at frame 30 have more to show,
 * followed at frame 75 by the start of the same file, up to frame 90. The picture passes both cuts
 * in [len] frames, with the new one coming from the top. Returns the clips that come in.
 */
fun EditorSession.passes(len: Long): List<Int> {
    val clip = put("counter.mp4", 0)
    val rest = apply(Command.Split(clip, rate.frameToSample(45)))!!
    apply(Command.TrimEnd(clip, rate.frameToSample(30)))
    val track = state.value.trackOf(rest)!!.id
    apply(Command.MoveClip(rest, track, rate.frameToSample(30)))
    val next = apply(Command.InsertMedia(state.value.clip(rest)!!.asset!!, track, rate.frameToSample(75)))!!
    apply(Command.TrimEnd(next, rate.frameToSample(90)))
    apply(Command.SetTransitions(track, Transition(TransitionKind.WipeDown, len)))
    return listOf(rest, next)
}

/** The numbers in the upper and in the lower half. */
fun Bitmap.numbers() = number(height / 4) to number(height * 3 / 4)

/** The number that the bars of `counter.mp4` spell in one row of a picture. */
fun Bitmap.number(y: Int = height / 2): Int = (0 until 8).fold(0) { n, bar ->
    val pixel = getPixel(width * (2 * bar + 1) / 16, y)
    n * 2 + if (Color.green(pixel) > 127) 1 else 0
}

fun near(expected: Int, actual: Int, slack: Int = 40) =
    Color.red(expected) - Color.red(actual) in -slack..slack &&
        Color.green(expected) - Color.green(actual) in -slack..slack &&
        Color.blue(expected) - Color.blue(actual) in -slack..slack

fun sampleTimes(film: File, kind: String): List<Long> = MediaExtractor().run {
    setDataSource(film.path)
    selectTrack((0 until trackCount).first { getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith(kind) })
    generateSequence { sampleTime.takeIf { it >= 0 }?.also { advance() } }.toList().also { release() }
}

/** The film's sound as (time in µs, loudness) for every sample, decoded by the system. */
fun loudness(film: File): List<Pair<Long, Int>> {
    val extractor = MediaExtractor().apply { setDataSource(film.path) }
    val track = (0 until extractor.trackCount)
        .first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
    extractor.selectTrack(track)
    val format = extractor.getTrackFormat(track)
    val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
    codec.configure(format, null, null, 0)
    codec.start()
    val info = MediaCodec.BufferInfo()
    val sound = mutableListOf<Pair<Long, Int>>()
    while (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0) {
        val input = codec.dequeueInputBuffer(1_000)
        if (input >= 0) {
            val size = extractor.readSampleData(codec.getInputBuffer(input)!!, 0)
            val end = if (size < 0) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
            codec.queueInputBuffer(input, 0, size.coerceAtLeast(0), extractor.sampleTime.coerceAtLeast(0), end)
            extractor.advance()
        }
        val output = codec.dequeueOutputBuffer(info, 1_000)
        if (output >= 0) {
            val samples = codec.getOutputBuffer(output)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
            for (i in 0 until info.size / 4) {
                sound += info.presentationTimeUs + i * 1_000_000L / 48_000 to kotlin.math.abs(samples.get(2 * i).toInt())
            }
            codec.releaseOutputBuffer(output, false)
        }
    }
    codec.release()
    extractor.release()
    return sound
}
