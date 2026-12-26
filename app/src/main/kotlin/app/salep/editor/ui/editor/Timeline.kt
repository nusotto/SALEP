package app.salep.editor.ui.editor

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.salep.editor.R
import app.salep.editor.core.Asset
import app.salep.editor.core.ClipView
import app.salep.editor.core.FrameRate
import app.salep.editor.core.Kind
import app.salep.editor.core.ProjectView
import app.salep.editor.core.TrackView
import app.salep.editor.ui.label
import app.salep.editor.ui.theme.Icons
import app.salep.editor.ui.theme.Palette
import app.salep.editor.ui.theme.Timecode
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong

val TrackHeight = 56.dp
val HeaderWidth = 104.dp
private val RulerHeight = 34.dp
private val HandleWidth = 26.dp

/** How far clips reach past the sides of the screen, whatever their real length. */
private val LaneMargin = 64.dp

private val CutReach = 6.dp

/** Between a clip and the edges of its track. */
private val ClipInset = 5.dp

/** How close to the line between two tracks a clip has to come to get one of its own there. */
private val GapReach = 10.dp

/** How far up or down a finger goes before it means that and not just a move in time. */
private val RowSlop = 16.dp

/** What a finger can hit. The button looks smaller. */
private val CutButtonSize = 40.dp

@Composable
fun Timeline(vm: EditorViewModel, view: ProjectView, modifier: Modifier = Modifier) {
    val timeline = vm.timeline
    val density = LocalDensity.current
    val headerPx = with(density) { HeaderWidth.toPx() }
    timeline.reach = with(density) { CutReach.toPx() }
    val haptics = LocalHapticFeedback.current
    val goTo = { x: Float -> if (vm.goTo(x)) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick) }
    // Rows run top to bottom, the z-order bottom to top.
    val rows = remember(view.tracks) { view.tracks.asReversed() }

    Column(
        modifier.clipToBounds().pinchToZoom(timeline::zoom).scrub(vm).drawWithContent {
            drawContent()
            // With nothing to point at it would only cross out the hint.
            if (rows.isNotEmpty()) playhead(timeline, view, headerPx)
        },
    ) {
        Row(Modifier.height(RulerHeight)) {
            Row(Modifier.width(HeaderWidth).fillMaxHeight().padding(horizontal = 4.dp, vertical = 3.dp), Arrangement.spacedBy(4.dp)) {
                val half = Modifier.weight(1f).fillMaxHeight()
                RulerSwitch(Icons.Magnet, R.string.magnet, view.magnet, half.testTag("magnet"), vm::toggleMagnet)
                RulerSwitch(Icons.Grid, R.string.quantize, view.quantize, half.testTag("quantize"), vm::toggleQuantize)
            }
            Ruler(
                timeline, view.rate,
                Modifier.weight(1f).fillMaxHeight().onSizeChanged { timeline.width = it.width }
                    .pointerInput(vm) { detectTapGestures { goTo(it.x) } },
            )
        }
        if (rows.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.TopCenter) {
                Text(stringResource(R.string.timeline_empty), color = Palette.Dim, style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            Row(Modifier.fillMaxSize().onSizeChanged { timeline.rowsHeight = it.height }.verticalScroll(timeline.rows)) {
                Column(Modifier.width(HeaderWidth)) {
                    rows.forEachIndexed { row, track ->
                        key(track.id) {
                            val shift = remember(timeline, row) { Modifier.rowShift(timeline, row) }
                            TrackHeader(vm, track, track.main && view.magnet, row, rows.size, shift)
                        }
                    }
                }
                Box(Modifier.weight(1f)) {
                    Column(
                        Modifier.testTag("lanes").tappable { x ->
                            vm.select(EditorViewModel.NONE)
                            if (x != null) goTo(x)
                        }.clipToBounds(),
                    ) {
                        rows.forEachIndexed { row, track ->
                            key(track.id) {
                                val shift = remember(timeline, row) { Modifier.rowShift(timeline, row) }
                                Lane(vm, view.rate, view.assets, track, goTo, shift)
                            }
                        }
                    }
                    LandingGhost(timeline, view, rows)
                }
            }
        }
    }
    EdgeScroll(vm)
    Glide(timeline)
}

/** Lets the picture catch up after a tap, so that it is plain where it went. */
@Composable
private fun Glide(timeline: TimelineState) {
    LaunchedEffect(timeline.glides) {
        val from = timeline.lag
        animate(1f, 0f, animationSpec = tween(180)) { left, _ -> timeline.lag = (from * left).roundToLong() }
    }
}

/** Clickable, and tells where the finger was, or null when it was a key or a screen reader. */
@Composable
private fun Modifier.tappable(onTap: (Float?) -> Unit): Modifier {
    val finger = remember { arrayOfNulls<Float>(1) }
    return pointerInput(Unit) {
        awaitEachGesture {
            finger[0] = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).position.x
            // The click comes with the last of these events, one pass earlier.
            do {
                val event = awaitPointerEvent(PointerEventPass.Final)
            } while (event.changes.any { it.pressed })
            finger[0] = null
        }
    }.clickable(interactionSource = null, indication = null) { onTap(finger[0]) }
}

/** Sits at the head of the ruler and changes how clips fall into place. */
@Composable
private fun RulerSwitch(icon: ImageVector, description: Int, on: Boolean, modifier: Modifier, onToggle: () -> Unit) {
    val name = stringResource(description)
    Box(
        modifier.clip(MaterialTheme.shapes.small).background(if (on) Palette.Line else Palette.Ground)
            .toggleable(on, role = Role.Switch) { onToggle() }.semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(18.dp), tint = if (on) Palette.Ink else Palette.Dim) }
}

/**
 * While a header is dragged, its row follows the finger and the rows it passes make room. To be
 * remembered: a new one looks like a change to whoever gets it.
 */
private fun Modifier.rowShift(timeline: TimelineState, row: Int) = graphicsLayer {
    val drag = timeline.trackDrag ?: return@graphicsLayer
    val height = TrackHeight.toPx()
    translationY = when (row) {
        drag.from -> timeline.trackDragOffset
        in drag.from + 1..drag.to -> -height
        in drag.to until drag.from -> height
        else -> 0f
    }
    alpha = if (row == drag.from) 0.85f else 1f
}

private fun Modifier.pinchToZoom(onZoom: (Float) -> Unit) = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } > 1) {
                onZoom(event.calculateZoom())
                event.changes.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
    }
}

/**
 * Dragging the timeline moves the playhead, always by whole frames. It holds on to cuts on the way
 * and stays where the finger leaves it.
 */
@Composable
private fun Modifier.scrub(vm: EditorViewModel): Modifier {
    val haptics = LocalHapticFeedback.current
    var rest by remember { mutableFloatStateOf(0f) }
    val state = remember(vm, haptics) {
        ScrollableState { delta ->
            val timeline = vm.timeline
            val view = vm.state.value
            val wanted = rest - delta
            val sample = (timeline.originSample + timeline.samples(wanted)).coerceAtLeast(0)
            val cut = vm.cutNear(sample)
            val frame = view.rate.sampleToFrame(cut ?: sample)
            val before = timeline.originSample
            if (frame != vm.playhead) {
                vm.seek(frame)
                if (cut != null) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            }
            // What did not add up to a whole frame waits for the next move, except at the ends.
            val moved = (timeline.originSample - before).toFloat() / timeline.samplesPerPx
            rest = if (frame == vm.playhead) wanted - moved else 0f
            delta
        }
    }
    val halt = remember(vm) {
        object : FlingBehavior {
            override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
                rest = 0f
                return 0f
            }
        }
    }
    return scrollable(state, Orientation.Horizontal, flingBehavior = halt)
}

/** Holding a clip near a side of the timeline keeps that moving, and a track near its top or bottom. */
@Composable
private fun EdgeScroll(vm: EditorViewModel) {
    val timeline = vm.timeline
    val dragging = timeline.clipDrag != null || timeline.trackDrag != null
    val zone = with(LocalDensity.current) { 28.dp.toPx() }
    /** How far [at] is into the zone at either end of [length]. */
    fun past(at: Float, length: Int) = when {
        at < zone -> at - zone
        at > length - zone -> at - (length - zone)
        else -> 0f
    }
    LaunchedEffect(dragging) {
        while (dragging) {
            withFrameNanos { }
            val climb = timeline.fingerY?.let { past(it, timeline.rowsHeight) } ?: 0f
            if (climb != 0f && timeline.rows.scrollBy(climb / 3) != 0f) timeline.dragAgain?.invoke()
            val step = if (timeline.clipDrag != null) past(timeline.fingerX, timeline.width) else 0f
            if (step != 0f) {
                val rate = vm.state.value.rate
                val target = timeline.originSample + timeline.samples(step / 3)
                val frame = rate.sampleToFrame(target.coerceAtLeast(0))
                if (frame != vm.playhead) vm.seek(frame)
                timeline.dragAgain?.invoke()
            }
        }
    }
}

/** This and what is in it take no more of the project than they show, so that other edits pass them by. */
@Composable
private fun Lane(
    vm: EditorViewModel, rate: FrameRate, assets: List<Asset>, track: TrackView, goTo: (Float) -> Unit, modifier: Modifier,
) {
    val timeline = vm.timeline
    val margin = with(LocalDensity.current) { LaneMargin.roundToPx() }
    // Read once, for what is built has to be what is placed. It is ready before it comes into sight.
    val near = remember(track, margin) { derivedStateOf { timeline.inSight(track.clips, beyond = 2 * margin) } }.value
    // A transition reaches into the clip before its cut.
    val cuts = near.flatMap { listOf(it, it + 1) }.distinct().filter { track.clips.getOrNull(it)?.cut != null }
    Layout(
        contents = listOf(
            {
                for (i in near) {
                    val clip = track.clips[i]
                    key(clip.id) { Clip(vm, rate, assets.find { it.id == clip.asset }, track.id, track.locked, clip, goTo) }
                }
            },
            { Spacer(Modifier.drawBehind { if (timeline.steady) cuts.forEach { passage(timeline, track.clips[it]) } }) },
            { cuts.forEach { i -> key(track.clips[i].id) { CutButton(vm, rate, track.clips[i]) } } },
        ),
        modifier = modifier.fillMaxWidth().height(TrackHeight).background(Palette.Well)
            .drawBehind { drawLine(Palette.Line, Offset(0f, size.height), Offset(size.width, size.height)) }
            .graphicsLayer { alpha = if (track.visible || track.kind == Kind.Audio) 1f else 0.4f },
    ) { (clips, passages, buttons), constraints ->
        // Reading the timeline here moves clips by layout alone, without recomposing them.
        val width = constraints.maxWidth
        val low = -margin.toLong()
        val high = width + margin.toLong()
        layout(width, constraints.maxHeight) {
            clips.forEachIndexed { i, measurable ->
                val clip = track.clips[near[i]]
                val left = timeline.x(timeline.start(clip)).coerceIn(low, high).toInt()
                val right = timeline.x(timeline.end(clip)).coerceIn(low, high).toInt()
                measurable.measure(Constraints.fixed((right - left).coerceAtLeast(1), constraints.maxHeight)).place(left, 0)
            }
            passages.single().measure(Constraints.fixed(width, constraints.maxHeight)).place(0, 0)
            val side = CutButtonSize.roundToPx()
            buttons.forEachIndexed { i, measurable ->
                val button = measurable.measure(Constraints.fixed(side, side))
                val at = cuts[i]
                val neighbours = listOf(track.clips[at - 1], track.clips[at])
                val x = timeline.x(track.clips[at].startSample)
                val roomy = neighbours.all { (it.endSample - it.startSample) / timeline.samplesPerPx > side }
                // The handles of a selected clip are just as close.
                val free = timeline.steady && neighbours.none { it.id == vm.selected }
                if (roomy && free && x in low..high) button.place(x.toInt() - side / 2, (constraints.maxHeight - side) / 2)
            }
        }
    }
}

/** Marks the part of two clips in which one passes over to the other. */
private fun DrawScope.passage(timeline: TimelineState, clip: ClipView) {
    val transition = clip.cut?.transition ?: return
    val from = timeline.x(transition.startSample).coerceIn(-1, size.width.toLong() + 1).toFloat()
    val to = timeline.x(transition.endSample).coerceIn(-1, size.width.toLong() + 1).toFloat()
    val top = 5.dp.toPx()
    drawRect(Palette.OnClip, Offset(from, top), Size(to - from, size.height - 2 * top), alpha = 0.4f)
}

/** Sits on the cut between two clips and leads to its transitions. */
@Composable
private fun CutButton(vm: EditorViewModel, rate: FrameRate, clip: ClipView) {
    val kind = clip.cut?.transition?.kind
    val time = rate.timecode(rate.sampleToFrame(clip.startSample))
    val name =
        if (kind == null) stringResource(R.string.transition_add, time)
        else stringResource(R.string.transition_at, stringResource(kind.label), time)
    Box(
        Modifier.testTag("cut ${clip.id}").clickable(interactionSource = null, indication = null, role = Role.Button) { vm.editCut(clip.id) }
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(24.dp).background(if (kind == null) Palette.Raised else Palette.Ink, MaterialTheme.shapes.small)
                .border(1.dp, Palette.OnClip, MaterialTheme.shapes.small),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Transition, null, Modifier.size(16.dp), tint = if (kind == null) Palette.Ink else Palette.OnClip) }
    }
}

@Composable
private fun Clip(
    vm: EditorViewModel, rate: FrameRate, asset: Asset?, track: Int, locked: Boolean, clip: ClipView, goTo: (Float) -> Unit,
) {
    val timeline = vm.timeline
    val haptics = LocalHapticFeedback.current
    val kind = asset?.kind ?: Kind.Text
    val isSelected = vm.selected == clip.id
    val name = asset?.name ?: clip.style?.text.orEmpty()
    val gone = asset != null && asset.id in vm.missing
    val pace = when (clip.speed) {
        NORMAL_SPEED -> ""
        0 -> stringResource(R.string.frozen) + " · "
        else -> speedLabel(clip.speed) + " · "
    }
    val description = stringResource(
        R.string.clip_description,
        stringResource(kind.label) + " " + pace + name,
        rate.timecode(rate.sampleToFrame(clip.startSample)),
        rate.timecode(rate.sampleToFrame(clip.endSample)),
    )
    val current by rememberUpdatedState(clip)
    val shape = RoundedCornerShape(4.dp)
    val margin = with(LocalDensity.current) { LaneMargin.roundToPx() }.toLong()
    val left = { timeline.x(timeline.start(current)).coerceAtLeast(-margin) }

    Box(
        Modifier.testTag("clip ${clip.id}").padding(horizontal = 0.5.dp, vertical = ClipInset)
            .graphicsLayer { alpha = if (timeline.clipDrag?.clip == clip.id) 0.3f else 1f }
            .clip(shape)
            .background(Palette.of(kind).copy(alpha = if (gone) 0.35f else 1f))
            .then(if (isSelected) Modifier.border(2.dp, Palette.Ink, shape) else Modifier)
            .semantics {
                contentDescription = description
                selected = isSelected
            }
            .tappable { x ->
                if (!isSelected) vm.select(clip.id) else if (x != null) goTo(left() + x)
            }
            .pointerInput(clip.id) {
                var dx = 0f
                var dy = 0f
                var grabY = 0f
                var from = 0L
                var origin = 0L
                var scrolled = 0
                fun move() {
                    val rows = vm.rows
                    val row = rows.indexOfFirst { it.id == track }
                    if (row < 0) return
                    val rise = dy + timeline.rows.value - scrolled
                    // Once it has gone up or down, coming back does not undo that.
                    if (timeline.fingerY != null || abs(dy) >= RowSlop.toPx()) {
                        timeline.fingerY = row * TrackHeight.toPx() + grabY - scrolled + dy
                    }
                    val leaves = timeline.fingerY != null && abs(rise) >= RowSlop.toPx()
                    val spot =
                        if (leaves) spotAt(rows, row, row + (grabY + rise) / TrackHeight.toPx(), GapReach / TrackHeight)
                        else Spot.On(track)
                    vm.drag(current, spot, from + timeline.samples(dx) + timeline.originSample - origin)
                }
                fun finish(commit: Boolean) {
                    timeline.endDrag()
                    vm.drop(commit)
                }
                detectDragGesturesAfterLongPress(
                    onDragStart = { grab ->
                        if (vm.beginDrag(current)) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            dx = 0f
                            dy = 0f
                            grabY = grab.y + ClipInset.toPx()
                            from = current.startSample
                            origin = timeline.originSample
                            scrolled = timeline.rows.value
                            timeline.fingerX = left() + grab.x
                            timeline.dragAgain = ::move
                            move()
                        }
                    },
                    onDragEnd = { finish(commit = true) },
                    onDragCancel = { finish(commit = false) },
                    onDrag = { change, amount ->
                        change.consume()
                        if (timeline.clipDrag != null) {
                            dx += amount.x
                            dy += amount.y
                            timeline.fingerX += amount.x
                            move()
                        }
                    },
                )
            },
    ) {
        if (asset != null && !gone) {
            Spacer(
                Modifier.fillMaxSize().drawBehind {
                    if (kind == Kind.Audio) wave(vm.art, timeline, current, asset, left()) else stills(vm.art, timeline, current, asset, left())
                },
            )
        }
        if (clip.keys.isNotEmpty()) Spacer(Modifier.fillMaxSize().drawBehind { keys(timeline, clip, left(), isSelected) })
        // The name stays in sight while the start of the clip is off to the left.
        val hidden: Density.() -> Int = { (-timeline.x(timeline.start(clip))).coerceIn(0, LaneMargin.roundToPx().toLong()).toInt() }
        val side = if (isSelected) 14.dp else 8.dp
        val picture = kind.isPicture && !gone
        Column(
            // Beside the button on the cut.
            Modifier.offset { IntOffset(hidden(), 0) }.padding(if (clip.cut == null) side else 16.dp, 5.dp, side, 5.dp)
                .align(if (asset == null || gone) Alignment.CenterStart else Alignment.TopStart),
        ) {
            Text(
                pace + name,
                // Pictures are of any colour, the name is not to get lost among them.
                if (picture) Modifier.offset(x = (-4).dp).background(Palette.of(kind), shape).padding(horizontal = 4.dp) else Modifier,
                color = Palette.OnClip, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (gone) {
                Text(
                    stringResource(R.string.missing_file),
                    color = Palette.Ink, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (isSelected && !locked) {
            TrimHandle(vm, clip, end = false, Modifier.align(Alignment.CenterStart).testTag("trim start"))
            TrimHandle(vm, clip, end = true, Modifier.align(Alignment.CenterEnd).testTag("trim end"))
        }
    }
}

/**
 * Where a clip from row [own] goes when the finger is [at] so many rows from the top. The line between
 * two rows is [reach] wide on either side, and what lies beyond the first or last row counts as well.
 * A clip that is alone on its track gains nothing from a new one right beside it.
 */
internal fun spotAt(rows: List<TrackView>, own: Int, at: Float, reach: Float): Spot {
    val line = at.roundToInt().coerceIn(0, rows.size)
    val near = abs(at - line) <= reach || at < 0 || at > rows.size
    if (!near) return Spot.On(rows[floor(at).toInt()].id)
    val alone = rows[own].let { it.clips.size == 1 && !it.main }
    return if (alone && (line == own || line == own + 1)) Spot.On(rows[own].id) else Spot.Between(line)
}

/** Marks the moments at which the clip is held to a place. [left] is where it is drawn from. */
private fun DrawScope.keys(timeline: TimelineState, clip: ClipView, left: Long, strong: Boolean) {
    val reach = 5.dp.toPx()
    for (key in clip.keys) {
        val x = (timeline.x(key) - left).toFloat()
        if (x < -reach || x > size.width + reach) continue
        val y = size.height - 8.dp.toPx()
        val path = Path().apply {
            moveTo(x, y - reach)
            lineTo(x + reach, y)
            lineTo(x, y + reach)
            lineTo(x - reach, y)
            close()
        }
        drawPath(path, Palette.OnClip, style = Stroke(2.dp.toPx()))
        drawPath(path, Palette.Ink, alpha = if (strong) 1f else 0.7f)
    }
}

@Composable
private fun TrimHandle(vm: EditorViewModel, clip: ClipView, end: Boolean, modifier: Modifier) {
    val timeline = vm.timeline
    val current by rememberUpdatedState(clip)
    val description = stringResource(if (end) R.string.trim_end else R.string.trim_start)
    Box(
        modifier.width(HandleWidth).fillMaxHeight()
            .semantics { contentDescription = description }
            .drawBehind {
                val bar = Size(5.dp.toPx(), size.height)
                val x = if (end) size.width - bar.width else 0f
                drawRect(Palette.Ink, Offset(x, 0f), bar)
                val grip = Offset(x + bar.width / 2, size.height / 2)
                drawLine(Palette.OnClip, grip.copy(y = grip.y - 6.dp.toPx()), grip.copy(y = grip.y + 6.dp.toPx()), 1.dp.toPx())
            }
            .pointerInput(clip.id, end) {
                var dx = 0f
                var from = 0L
                detectHorizontalDragGestures(
                    onDragStart = {
                        dx = 0f
                        from = if (end) current.endSample else current.startSample
                    },
                    onDragEnd = { vm.finishTrim(commit = true) },
                    onDragCancel = { vm.finishTrim(commit = false) },
                    onHorizontalDrag = { change, amount ->
                        change.consume()
                        dx += amount
                        vm.trim(current, end, from + timeline.samples(dx))
                    },
                )
            },
    )
}

/** Shows exactly where a dragged clip will land, as the core sees it. */
@Composable
private fun LandingGhost(timeline: TimelineState, view: ProjectView, rows: List<TrackView>) {
    Box(
        Modifier.fillMaxWidth().height(TrackHeight * rows.size).clipToBounds().drawBehind {
            val drag = timeline.clipDrag ?: return@drawBehind
            val clip = view.clip(drag.clip) ?: return@drawBehind
            val row = TrackHeight.toPx()
            // Between two tracks it is flat and lies on the line.
            val height = if (drag.spot is Spot.On) row else row / 2
            val y = when (val spot = drag.spot) {
                is Spot.On -> rows.indexOfFirst { it.id == spot.track } * row
                is Spot.Between -> {
                    val line = spot.rows * row
                    val thick = 3.dp.toPx()
                    drawRect(Palette.Ink, Offset(0f, (line - thick / 2).coerceIn(0f, size.height - thick)), Size(size.width, thick))
                    (line - height / 2).coerceIn(0f, size.height - height)
                }
            }
            val start = drag.landing ?: drag.at
            val low = -size.width.toLong()
            val high = 2 * size.width.toLong()
            val left = timeline.x(start).coerceIn(low, high).toFloat()
            val right = timeline.x(start + drag.length).coerceIn(low, high).toFloat()
            val top = Offset(left, y + ClipInset.toPx())
            val box = Size((right - left).coerceAtLeast(1f), height - 2 * ClipInset.toPx())
            val corner = CornerRadius(4.dp.toPx())
            if (drag.landing != null) {
                drawRoundRect(Palette.of(view.kindOf(clip)), top, box, corner, alpha = 0.85f)
                drawRoundRect(Palette.Ink, top, box, corner, style = Stroke(2.dp.toPx()))
            } else {
                drawRoundRect(Palette.Warning, top, box, corner, style = Stroke(2.dp.toPx()))
            }
        },
    )
}

/**
 * The line stands for the current frame. Zoomed in far enough it opens up to the full width of
 * that frame, so that it is plain which picture a cut keeps.
 */
private fun DrawScope.playhead(timeline: TimelineState, view: ProjectView, left: Float) {
    val x = left + (size.width - left) / 2
    val rate = view.rate
    val frame = rate.sampleToFrame(timeline.originSample)
    val width = (rate.frameToSample(frame + 1) - rate.frameToSample(frame)).toFloat() / timeline.samplesPerPx
    if (width > 4.dp.toPx()) drawRect(Palette.Ink, Offset(x, 0f), Size(width, size.height), alpha = 0.16f)
    drawRect(Palette.Ink, Offset(x - 1.dp.toPx(), 0f), Size(2.dp.toPx(), size.height))
}

/** Label spacing in frames for the current zoom: whole frames up close, round times further out. */
internal fun rulerStep(framesPerSecond: Long, pxPerFrame: Float, minPx: Float): Long {
    val fine = listOf(1L, 2L, 5L, 10L).filter { it < framesPerSecond }
    val seconds = listOf(1L, 2L, 5L, 10L, 30L, 60L, 120L, 300L, 600L, 1800L, 3600L).map { it * framesPerSecond }
    return (fine + seconds).firstOrNull { it * pxPerFrame >= minPx } ?: seconds.last()
}

@Composable
private fun Ruler(timeline: TimelineState, rate: FrameRate, modifier: Modifier) {
    val measurer: TextMeasurer = rememberTextMeasurer(cacheSize = 32)
    val style = MaterialTheme.typography.labelSmall.copy(color = Palette.Dim, fontFeatureSettings = Timecode.fontFeatureSettings)
    Box(
        modifier.testTag("ruler").clipToBounds().drawBehind {
            val spp = timeline.samplesPerPx
            val half = size.width.toLong() / 2
            val first = rate.sampleToFrame((timeline.shownSample - half * spp).coerceAtLeast(0))
            val last = rate.sampleToFrame(timeline.shownSample + half * spp) + 1
            val pxPerFrame = rate.frameToSample(1000) / 1000f / spp
            val perSecond = (rate.num + rate.den - 1L) / rate.den
            val step = rulerStep(perSecond, pxPerFrame, 72.dp.toPx())
            if (pxPerFrame >= 5.dp.toPx()) {
                for (frame in first..last) tick(timeline.x(rate.frameToSample(frame)), 5.dp.toPx())
            } else {
                val minor = (step / 5).coerceAtLeast(1)
                for (frame in first / minor * minor..last step minor) tick(timeline.x(rate.frameToSample(frame)), 5.dp.toPx())
            }
            for (frame in first / step * step..last step step) {
                val x = timeline.x(rate.frameToSample(frame))
                tick(x, 10.dp.toPx())
                drawText(measurer.measure(rate.timecode(frame), style), topLeft = Offset(x + 4.dp.toPx(), 2.dp.toPx()))
            }
        },
    )
}

private fun DrawScope.tick(x: Long, height: Float) =
    drawLine(Palette.Dim, Offset(x.toFloat(), size.height - height), Offset(x.toFloat(), size.height), 1.dp.toPx())
