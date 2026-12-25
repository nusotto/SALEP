package app.salep.editor.ui.editor

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.salep.editor.core.CanvasBox
import app.salep.editor.core.ProjectView
import app.salep.editor.ui.theme.Palette
import kotlin.math.atan2

/** How close to the corner a finger takes hold of it. */
private val CornerReach = 28.dp

/** Keeps the corner in reach when the picture is larger than the preview. */
private val CornerInset = 14.dp

/**
 * Lies over the picture. A tap selects what is there, a finger moves what is selected, two zoom and
 * turn it, and its lower right corner does the same with one.
 */
@Composable
fun PreviewFrame(vm: EditorViewModel, view: ProjectView, modifier: Modifier = Modifier) {
    val haptics = LocalHapticFeedback.current
    val project by rememberUpdatedState(view)
    Spacer(
        modifier.fillMaxSize().testTag("preview").clipToBounds()
            .pointerInput(vm) {
                fun stage() = Stage(size.width.toFloat(), size.height.toFloat(), project.width, project.height)
                handle(vm, ::stage) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick) }
            }
            .drawBehind {
                if (vm.playing) return@drawBehind
                val stage = Stage(size.width, size.height, view.width, view.height)
                guides(stage, vm.holds)
                val clip = view.clip(vm.selected) ?: return@drawBehind
                val box = vm.boxOf(clip) ?: return@drawBehind
                frame(stage, box, free = view.trackOf(clip.id)?.locked == false)
            },
    )
}

/** Where the lower right corner is within easy reach. */
private fun corner(stage: Stage, box: CanvasBox, area: Size, inset: Float): Offset {
    val corner = stage.onScreen(box.corners[2])
    return Offset(corner.x.coerceIn(inset, area.width - inset), corner.y.coerceIn(inset, area.height - inset))
}

private suspend fun PointerInputScope.handle(vm: EditorViewModel, stage: () -> Stage, onCatch: () -> Unit) = awaitEachGesture {
    val down = awaitFirstDown()
    val stage = stage()
    val area = Size(size.width.toFloat(), size.height.toFloat())
    val start = stage.onCanvas(down.position)
    val box = vm.selectedClip?.let(vm::boxOf)
    // The corner turns the picture around its middle, as long as one finger holds it.
    val pivot = box?.takeIf { (corner(stage, it, area, CornerInset.toPx()) - down.position).getDistance() <= CornerReach.toPx() }
        ?.let { stage.onScreen(it.middle) }

    var way = Offset.Zero
    var zoomed = 1f
    var turned = 0f
    var moving = false
    var held = false
    do {
        val event = awaitPointerEvent()
        if (event.changes.any { it.isConsumed }) break
        val alone = event.changes.singleOrNull { it.pressed }
        var pan = event.calculatePan()
        var zoom = event.calculateZoom()
        var turn = event.calculateRotation()
        if (pivot != null && alone != null && alone.previousPressed) {
            val (from, to) = alone.previousPosition - pivot to alone.position - pivot
            pan = Offset.Zero
            zoom = to.getDistance() / from.getDistance().coerceAtLeast(1f)
            turn = angle(to) - angle(from)
            if (turn > 180f) turn -= 360f else if (turn < -180f) turn += 360f
        }
        if (!moving) {
            way += event.calculatePan()
            zoomed *= zoom
            turned += turn
            val reach = event.calculateSpread()
            moving = way.getDistance() > viewConfiguration.touchSlop || reach * kotlin.math.abs(1 - zoomed) > viewConfiguration.touchSlop
            if (moving) {
                held = vm.grab(start.x, start.y)
                // Nothing of what the finger did so far is lost.
                pan = if (pivot != null && alone != null) Offset.Zero else way
                zoom = zoomed
                turn = turned
            }
        }
        if (moving && event.changes.any { it.positionChanged() }) {
            if (held && vm.place(pan.x / stage.size.width, pan.y / stage.size.height, zoom, turn)) onCatch()
            event.changes.forEach { it.consume() }
        }
    } while (event.changes.any { it.pressed })
    if (held) vm.letGo() else if (!moving) vm.tapAt(start.x, start.y)
}

/** How far the fingers are apart, on average from their middle. */
private fun androidx.compose.ui.input.pointer.PointerEvent.calculateSpread(): Float {
    val down = changes.filter { it.pressed }
    if (down.size < 2) return 0f
    val middle = down.fold(Offset.Zero) { sum, it -> sum + it.position } / down.size.toFloat()
    return down.map { (it.position - middle).getDistance() }.average().toFloat()
}

private fun angle(way: Offset) = Math.toDegrees(atan2(way.y, way.x).toDouble()).toFloat()

private fun DrawScope.frame(stage: Stage, box: CanvasBox, free: Boolean) {
    val corners = box.corners.map(stage::onScreen)
    val path = Path().apply {
        moveTo(corners[0].x, corners[0].y)
        for (corner in corners.drop(1)) lineTo(corner.x, corner.y)
        close()
    }
    // Dark beneath light can be seen on any picture.
    drawPath(path, Palette.OnClip, alpha = 0.5f, style = Stroke(3.dp.toPx()))
    drawPath(path, Palette.Ink, style = Stroke(1.5.dp.toPx()))
    if (!free) return
    val at = corner(stage, box, size, CornerInset.toPx())
    drawCircle(Palette.OnClip, 9.dp.toPx(), at, alpha = 0.5f)
    drawCircle(Palette.Ink, 7.5.dp.toPx(), at)
}

/** Lines through the middle while a picture holds on to it. */
private fun DrawScope.guides(stage: Stage, holds: Set<Hold>) {
    val (corner, area) = stage.corner to stage.size
    val middle = corner + Offset(area.width / 2, area.height / 2)
    val dashes = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
    fun line(from: Offset, to: Offset) = drawLine(Palette.Ink, from, to, 1.dp.toPx(), pathEffect = dashes)
    if (Hold.Across in holds) line(Offset(middle.x, corner.y), Offset(middle.x, corner.y + area.height))
    if (Hold.Down in holds) line(Offset(corner.x, middle.y), Offset(corner.x + area.width, middle.y))
}
