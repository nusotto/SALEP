package app.salep.editor.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.salep.editor.R
import app.salep.editor.core.Asset
import app.salep.editor.core.ClipView
import app.salep.editor.core.Crop
import app.salep.editor.core.Kind
import app.salep.editor.ui.theme.Palette
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** The sides of a crop that a finger has hold of; all of them move the whole. */
internal enum class Side { Left, Top, Right, Bottom }

private const val WHOLE = 1000f

/** As much as the core insists on. */
private const val LEAST = 50f

/** What is left of the picture, in thousandths from its upper left corner. */
private val Crop.rest get() = Rect(left.toFloat(), top.toFloat(), WHOLE - right, WHOLE - bottom)

private fun Rect.asCrop() = Crop(left.roundToInt(), top.roundToInt(), (WHOLE - right).roundToInt(), (WHOLE - bottom).roundToInt())

/** The sides within [reachX] and [reachY] of a finger, or all of them for one further inside. */
internal fun Crop.sidesNear(x: Float, y: Float, reachX: Float, reachY: Float): Set<Side> {
    val rest = rest
    if (x !in rest.left - reachX..rest.right + reachX || y !in rest.top - reachY..rest.bottom + reachY) return emptySet()
    fun nearer(low: Float, high: Float, at: Float, reach: Float, first: Side, last: Side): Side? {
        val (a, b) = abs(at - low) to abs(at - high)
        return if (min(a, b) > reach) null else if (a <= b) first else last
    }
    val near = setOfNotNull(
        nearer(rest.left, rest.right, x, reachX, Side.Left, Side.Right), nearer(rest.top, rest.bottom, y, reachY, Side.Top, Side.Bottom),
    )
    return near.ifEmpty { Side.entries.toSet() }
}

/** The largest middle part of the picture with that much width for its height, both in thousandths. */
internal fun largest(ratio: Float): Crop {
    val width = min(WHOLE, WHOLE * ratio)
    val height = width / ratio
    return Rect(Offset((WHOLE - width) / 2, (WHOLE - height) / 2), Size(width, height)).asCrop()
}

/** Moves [sides] by that much. With a [ratio] the others follow, all but the ones across from them. */
internal fun Crop.dragged(sides: Set<Side>, dx: Float, dy: Float, ratio: Float?): Crop {
    val r = rest
    if (sides.size == Side.entries.size) {
        return r.translate(dx.coerceIn(-r.left, WHOLE - r.right), dy.coerceIn(-r.top, WHOLE - r.bottom)).asCrop()
    }
    val free = Rect(
        left = if (Side.Left in sides) (r.left + dx).coerceIn(0f, r.right - LEAST) else r.left,
        top = if (Side.Top in sides) (r.top + dy).coerceIn(0f, r.bottom - LEAST) else r.top,
        right = if (Side.Right in sides) (r.right + dx).coerceIn(r.left + LEAST, WHOLE) else r.right,
        bottom = if (Side.Bottom in sides) (r.bottom + dy).coerceIn(r.top + LEAST, WHOLE) else r.bottom,
    )
    if (ratio == null) return free.asCrop()

    /** How far it can grow away from the side that stays, or from the middle. */
    fun room(first: Side, last: Side, low: Float, high: Float) = when {
        first in sides -> high
        last in sides -> WHOLE - low
        else -> 2 * min((low + high) / 2, WHOLE - (low + high) / 2)
    }
    val across = Side.Left in sides || Side.Right in sides
    val most = min(room(Side.Left, Side.Right, r.left, r.right), room(Side.Top, Side.Bottom, r.top, r.bottom) * ratio)
    val width = (if (across) free.width else free.height * ratio).coerceIn(min(max(LEAST, LEAST * ratio), most), most)
    val height = width / ratio
    fun start(first: Side, last: Side, low: Float, high: Float, length: Float) = when {
        first in sides -> high - length
        last in sides -> low
        else -> (low + high - length) / 2
    }
    val corner = Offset(
        start(Side.Left, Side.Right, r.left, r.right, width), start(Side.Top, Side.Bottom, r.top, r.bottom, height),
    )
    return Rect(corner, Size(width, height)).asCrop()
}

private const val PATIENCE_MS = 150L

private val shapes = listOf(1 to 1, 9 to 16, 4 to 5, 3 to 4, 4 to 3, 16 to 9)

/** Cuts a part out of the picture, which the preview above shows at once. */
@Composable
fun CropPanel(vm: EditorViewModel, clip: ClipView, asset: Asset, modifier: Modifier = Modifier) {
    val (wide, high) = asset.upright
    // Which proportions hold, if any.
    var chosen by remember(clip.id) { mutableStateOf<Pair<Int, Int>?>(null) }
    fun ratio(shape: Pair<Int, Int>?) = shape?.let { (w, h) -> w.toFloat() * high / (h * wide) }
    Column(modifier.fillMaxWidth().background(Palette.Ground)) {
        PanelHead(R.string.crop, vm::closePanel) {
            TextButton({ chosen = null; vm.setCrop(Crop()); vm.settle() }, enabled = clip.crop != Crop()) { Text(stringResource(R.string.reset)) }
        }
        val still by stillAt(vm, clip, asset)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), Alignment.Center) {
            val shape = wide / high.toFloat()
            Field(
                clip.crop, still,
                Modifier.aspectRatio(shape, matchHeightConstraintsFirst = maxWidth / maxHeight > shape),
                onDrag = { sides, dx, dy, from -> vm.setCrop(from.dragged(sides, dx, dy, ratio(chosen))) },
                onDone = vm::settle,
            )
        }
        // In one row, so that the picture keeps the room.
        Row(
            Modifier.horizontalScroll(rememberScrollState()).selectableGroup().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Choice(stringResource(R.string.crop_free), chosen == null) { chosen = null }
            for (it in shapes) Choice("${it.first}:${it.second}", chosen == it) {
                chosen = it
                vm.setCrop(largest(ratio(it)!!))
                vm.settle()
            }
        }
    }
}

/**
 * What [asset] shows at the playhead. One is fetched at a time, the first at once and any other when
 * the playhead has come to rest: a whole picture takes the decoders longer than a finger stays.
 */
@Composable
private fun stillAt(vm: EditorViewModel, clip: ClipView, asset: Asset): State<ImageBitmap?> {
    val now by rememberUpdatedState(clip)
    return produceState(null, vm, asset.id) {
        var patience = 0L
        snapshotFlow {
            when {
                vm.playing -> null
                asset.kind == Kind.Image -> 0L
                else -> now.sourceUsAt(vm.timeline.originSample.coerceIn(now.startSample, now.endSample - 1))
            }
        }.collectLatest { us ->
            if (us == null) return@collectLatest
            delay(patience)
            patience = PATIENCE_MS
            value = vm.still(asset, us)?.asImageBitmap()
        }
    }
}

/** The whole picture, with what goes in the shade. */
@Composable
private fun Field(
    crop: Crop, still: ImageBitmap?, modifier: Modifier,
    onDrag: (sides: Set<Side>, dx: Float, dy: Float, from: Crop) -> Unit, onDone: () -> Unit,
) {
    val now by rememberUpdatedState(crop)
    val drag by rememberUpdatedState(onDrag)
    Spacer(
        modifier.testTag("crop").drawBehind { field(now, still) }.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val (perX, perY) = WHOLE / size.width to WHOLE / size.height
                val from = now
                val reach = 28.dp.toPx()
                val sides = from.sidesNear(down.position.x * perX, down.position.y * perY, reach * perX, reach * perY)
                if (sides.isEmpty()) return@awaitEachGesture
                down.consume()
                var way = Offset.Zero
                drag(down.id) {
                    way += it.positionChange()
                    it.consume()
                    drag(sides, way.x * perX, way.y * perY, from)
                }
                onDone()
            }
        },
    )
}

private fun DrawScope.field(crop: Crop, still: ImageBitmap?) {
    drawRect(Palette.Line)
    if (still != null) drawImage(still, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
    val rest = crop.rest.let { Rect(it.left * size.width, it.top * size.height, it.right * size.width, it.bottom * size.height) }
        .let { Rect(it.left / WHOLE, it.top / WHOLE, it.right / WHOLE, it.bottom / WHOLE) }
    fun shade(left: Float, top: Float, right: Float, bottom: Float) =
        drawRect(Palette.OnClip, Offset(left, top), Size(right - left, bottom - top), alpha = 0.65f)
    shade(0f, 0f, size.width, rest.top)
    shade(0f, rest.bottom, size.width, size.height)
    shade(0f, rest.top, rest.left, rest.bottom)
    shade(rest.right, rest.top, size.width, rest.bottom)
    for (third in 1..2) {
        val (x, y) = rest.left + rest.width * third / 3 to rest.top + rest.height * third / 3
        drawLine(Palette.Ink, Offset(x, rest.top), Offset(x, rest.bottom), 1.dp.toPx(), alpha = 0.4f)
        drawLine(Palette.Ink, Offset(rest.left, y), Offset(rest.right, y), 1.dp.toPx(), alpha = 0.4f)
    }
    drawRect(Palette.Ink, rest.topLeft, rest.size, style = Stroke(1.5.dp.toPx()))
    val arm = min(16.dp.toPx(), min(rest.width, rest.height) / 3)
    for ((x, inX) in listOf(rest.left to 1, rest.right to -1)) for ((y, inY) in listOf(rest.top to 1, rest.bottom to -1)) {
        drawLine(Palette.Ink, Offset(x, y), Offset(x + arm * inX, y), 4.dp.toPx())
        drawLine(Palette.Ink, Offset(x, y), Offset(x, y + arm * inY), 4.dp.toPx())
    }
}
