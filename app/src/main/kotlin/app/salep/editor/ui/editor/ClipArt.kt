package app.salep.editor.ui.editor

import android.graphics.Paint
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.salep.editor.core.Asset
import app.salep.editor.core.ClipView
import app.salep.editor.core.Kind
import app.salep.editor.core.SAMPLE_RATE
import app.salep.editor.media.MediaLibrary
import app.salep.editor.ui.theme.Palette
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * What clips on the timeline show: pictures out of videos, and how loud sounds are. Whatever is not
 * there yet is fetched, one after another, for the next time it is drawn. While [busy], as in
 * playing, nothing is. Belongs to the main thread.
 */
internal class ClipArt(private val library: MediaLibrary, private val scope: CoroutineScope, private val busy: () -> Boolean) {
    private sealed interface Wish
    private data class Still(val asset: Int, val us: Long) : Wish
    private data class Minute(val asset: Int, val index: Long) : Wish

    private val stills = object : LruCache<Still, ImageBitmap>(STILL_BYTES) {
        override fun sizeOf(key: Still, value: ImageBitmap) = value.width * value.height * 4
    }
    private val waves = LruCache<Minute, Wave>(MINUTES)

    /** What to fetch and how, the latest at the end. */
    private val wishes = LinkedHashMap<Wish, suspend () -> Boolean>()
    private val hopeless = mutableSetOf<Wish>()
    private var fetching: Wish? = null
    private var work: Job? = null

    /** Counts what has come in, so that drawing notices. */
    private var arrived by mutableIntStateOf(0)

    /** What [asset] shows at [us], [height] pixels high, if it is there already. */
    fun still(asset: Asset, us: Long, height: Int): ImageBitmap? {
        val key = Still(asset.id, us)
        return stills.get(key) ?: null.also {
            wish(key) { library.still(asset, us, height, exact = false)?.let { stills.put(key, it.asImageBitmap()) } != null }
        }
    }

    /** One minute of the sound of [asset], if it is there already. */
    fun wave(asset: Asset, minute: Long): Wave? {
        val key = Minute(asset.id, minute)
        return waves.get(key) ?: null.also {
            wish(key) { library.loudness(asset, minute * STEPS, STEPS)?.let { waves.put(key, Wave(it)) } != null }
        }
    }

    private fun wish(key: Wish, fetch: suspend () -> Boolean) {
        // Read while drawing, both bring it back here when they change.
        arrived
        if (busy() || key == fetching || key in hopeless) return
        wishes.remove(key)
        wishes[key] = fetch
        // The timeline may have moved on from the oldest.
        if (wishes.size > MOST_WISHES) wishes.remove(wishes.keys.first())
        if (work?.isActive != true) work = scope.launch { fetchAll() }
    }

    private suspend fun fetchAll() {
        // Lets a whole screen of wishes come together, and a finger pass by.
        delay(PATIENCE_MS)
        while (wishes.isNotEmpty() && !busy()) {
            val (key, fetch) = wishes.entries.last()
            wishes.remove(key)
            fetching = key
            if (!fetch()) hopeless += key
            fetching = null
            arrived++
        }
        wishes.clear()
    }

    private companion object {
        const val STILL_BYTES = 24 shl 20
        const val MINUTES = 240
        const val MOST_WISHES = 64
        const val PATIENCE_MS = 80L
    }
}

/** Steps of a hundredth of a second in a minute. */
private const val STEPS = 6000

/** How loud a stretch of sound is from step to step. */
internal class Wave(private val steps: ByteArray) {
    /** The same in steps [ROUGH] times as long. */
    private val rough = ByteArray((steps.size + ROUGH - 1) / ROUGH) { most(steps, it * ROUGH, (it + 1) * ROUGH).toByte() }

    /** The loudest from step [from] until before [to], or at [from] alone, up to 255. */
    fun loudest(from: Int, to: Int): Int =
        if (to - from < 2 * ROUGH) most(steps, from, to.coerceAtLeast(from + 1)) else most(rough, from / ROUGH, (to + ROUGH - 1) / ROUGH)

    private fun most(of: ByteArray, from: Int, to: Int): Int {
        var most = 0
        for (i in from until min(to, of.size)) most = maxOf(most, of[i].toInt() and 0xFF)
        return most
    }

    private companion object {
        const val ROUGH = 32
    }
}

/** How much of its loudness the clip lets through at [sample], counted from its start: 1 is all of it. */
internal fun ClipView.strength(sample: Long): Float {
    val left = endSample - startSample - sample
    val coming = if (sound.fadeIn > 0) (sample / sound.fadeIn.toFloat()).coerceIn(0f, 1f) else 1f
    val going = if (sound.fadeOut > 0) (left / sound.fadeOut.toFloat()).coerceIn(0f, 1f) else 1f
    return sound.volume / 1000f * coming * going
}

/**
 * The moment to show for [us] where one picture stands for [apart] microseconds. They lie at powers
 * of two times an eighth of a second, so that most of them serve for the next zoom as well.
 */
internal fun momentNear(us: Long, apart: Long): Long {
    var grid = 125_000L
    while (grid * 2 <= apart) grid *= 2
    return us / grid * grid
}

/** Fills a clip with pictures of what is in it. [left] is where it is drawn from. */
internal fun DrawScope.stills(art: ClipArt, timeline: TimelineState, clip: ClipView, asset: Asset, left: Long) {
    val (wide, high) = asset.upright
    val height = size.height.roundToInt()
    val width = (height * wide / high).coerceIn(height / 3, height * 3)
    val start = timeline.x(timeline.start(clip)) - left
    val apart = width * timeline.samplesPerPx
    for (i in (-start).coerceAtLeast(0) / width..(size.width.toLong() - start) / width) {
        val us = if (asset.kind == Kind.Image) 0 else momentNear(clip.sourceUsAt(timeline.start(clip) + i * apart), apart * clip.speed * 1000 / SAMPLE_RATE)
        val still = art.still(asset, us, height) ?: continue
        drawImage(still, dstOffset = IntOffset((start + i * width).toInt(), 0), dstSize = IntSize(width, height))
    }
}

private val wavePaint = Paint().apply { color = Palette.OnClip.copy(alpha = 0.55f).toArgb() }

/** Draws how loud a clip is, from the bottom up. [left] is where it is drawn from. */
internal fun DrawScope.wave(art: ClipArt, timeline: TimelineState, clip: ClipView, asset: Asset, left: Long) {
    val bar = 2.dp.roundToPx()
    val apart = bar + 1.dp.roundToPx()
    val each = apart * timeline.samplesPerPx
    // Zoomed out this far there would be hours to read for a few pixels.
    if (each > 10 * SAMPLE_RATE) return
    val first = timeline.start(clip)
    val start = timeline.x(first) - left
    val top = size.height * 0.36f
    val lines = drawContext.canvas.nativeCanvas
    var minute = -1L
    var wave: Wave? = null
    for (i in (-start).coerceAtLeast(0) / apart..(size.width.toLong() - start) / apart) {
        val at = first + i * each
        if (at >= timeline.end(clip)) break
        val step = clip.sourceUsAt(at) / 10_000
        if (step / STEPS != minute) {
            minute = step / STEPS
            wave = art.wave(asset, minute)
        }
        val from = (step % STEPS).toInt()
        val loud = (wave ?: continue).loudest(from, from + (each * clip.speed / (SAMPLE_RATE * 10)).toInt()) / 255f * clip.strength(at - clip.startSample)
        val high = (size.height - top) * loud.coerceAtMost(1f)
        val x = (start + i * apart).toFloat()
        lines.drawRect(x, size.height - high.coerceAtLeast(1.dp.toPx()), x + bar, size.height, wavePaint)
    }
}
