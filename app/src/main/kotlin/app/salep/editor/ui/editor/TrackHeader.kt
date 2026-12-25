package app.salep.editor.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.salep.editor.R
import app.salep.editor.core.Kind
import app.salep.editor.core.TrackFlag
import app.salep.editor.core.TrackView
import app.salep.editor.ui.RenameDialog
import app.salep.editor.ui.label
import app.salep.editor.ui.theme.Icons
import app.salep.editor.ui.theme.Palette
import kotlin.math.roundToInt

/** Reorders, names and switches a track. The rest of its options open from the name. */
@Composable
fun TrackHeader(vm: EditorViewModel, track: TrackView, holds: Boolean, row: Int, rowCount: Int, modifier: Modifier = Modifier) {
    val label = track.label()
    val color = Palette.of(track.kind)
    Row(
        modifier.fillMaxWidth().height(TrackHeight).background(Palette.Ground).drawBehind {
            drawRect(color, size = Size(3.dp.toPx(), size.height))
            drawLine(Palette.Line, Offset(0f, size.height), Offset(size.width, size.height))
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.width(40.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
            Handle(vm, track, label, row, rowCount, Modifier.weight(1f))
            Name(vm, track, label, holds, row, rowCount, Modifier.weight(1f))
        }
        Column(Modifier.width(32.dp)) {
            if (track.kind != Kind.Audio) Switch(vm, track, TrackFlag.Visible, stringResource(R.string.track_visible, label), Modifier.weight(1f))
            // A hidden video is still heard, so its sound has a button of its own.
            if (track.isHeard) Switch(vm, track, TrackFlag.Muted, stringResource(R.string.track_muted, label), Modifier.weight(1f))
        }
        Switch(vm, track, TrackFlag.Locked, stringResource(R.string.track_locked, label), Modifier.width(32.dp))
    }
}

/** Whether there is something to silence on it, or to let be heard again. */
private val TrackView.isHeard get() = kind == Kind.Audio || hasSound || muted

/** The ways up and down that are open to a track, each with how it changes the z-order. */
private fun ways(row: Int, rowCount: Int) = listOf(
    Triple(R.string.menu_track_up, 1, row > 0),
    Triple(R.string.menu_track_down, -1, row < rowCount - 1),
)

@Composable
private fun Handle(vm: EditorViewModel, track: TrackView, label: String, row: Int, rowCount: Int, modifier: Modifier) {
    val timeline = vm.timeline
    val from by rememberUpdatedState(row)
    val rows by rememberUpdatedState(rowCount)
    val description = stringResource(R.string.track_move, label)
    // For whoever cannot drag.
    val steps = ways(row, rowCount).filter { it.third }
        .map { (text, by) -> CustomAccessibilityAction(stringResource(text)) { vm.raiseTrack(track.id, by); true } }
    Box(
        modifier.fillMaxWidth().testTag("handle ${track.id}")
            .semantics {
                contentDescription = description
                customActions = steps
            }
            .pointerInput(track.id) {
                var dy = 0f
                var grabbed = 0f
                var scrolled = 0
                fun move() {
                    timeline.fingerY = grabbed + dy
                    timeline.trackDragOffset = dy + timeline.rows.value - scrolled
                    val to = from + (timeline.trackDragOffset / TrackHeight.toPx()).roundToInt()
                    timeline.trackDrag = TrackDrag(from, to.coerceIn(0, rows - 1))
                }
                detectVerticalDragGestures(
                    onDragStart = { grab ->
                        dy = 0f
                        scrolled = timeline.rows.value
                        grabbed = from * TrackHeight.toPx() + grab.y - scrolled
                        timeline.trackDragOffset = 0f
                        timeline.trackDrag = TrackDrag(from, from)
                        timeline.dragAgain = ::move
                    },
                    onDragEnd = {
                        timeline.endDrag()
                        vm.finishTrackDrag()
                    },
                    onDragCancel = {
                        timeline.endDrag()
                        timeline.trackDrag = null
                    },
                    onVerticalDrag = { change, amount ->
                        change.consume()
                        dy += amount
                        move()
                    },
                )
            },
        contentAlignment = Alignment.BottomCenter,
    ) { Icon(Icons.Handle, null, Modifier.size(20.dp), tint = Palette.Dim) }
}

@Composable
private fun Name(vm: EditorViewModel, track: TrackView, label: String, holds: Boolean, row: Int, rowCount: Int, modifier: Modifier) {
    var open by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    if (naming) {
        RenameDialog(track.name, without = true, onDismiss = { naming = false }) { vm.renameTrack(track.id, it); naming = false }
    }
    val description = stringResource(if (holds) R.string.track_options_main else R.string.track_options, label)
    Box(
        modifier.fillMaxWidth().testTag("track ${track.id}")
            .clickable(role = Role.Button) { open = true }
            .semantics(mergeDescendants = true) { contentDescription = description },
        contentAlignment = Alignment.TopCenter,
    ) {
        Row(
            Modifier.padding(start = 4.dp, end = 1.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                label, Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (holds) Icon(Icons.Magnet, null, Modifier.size(12.dp), tint = Palette.Dim)
        }
        DropdownMenu(open, onDismissRequest = { open = false }, containerColor = Palette.Raised) {
            @Composable
            fun option(text: Int, flag: TrackFlag, on: Boolean, enabled: Boolean = true) = DropdownMenuItem(
                text = { Text(stringResource(text)) },
                onClick = { vm.setTrack(track.id, flag, !on) },
                leadingIcon = { if (on) Icon(Icons.Check, null, Modifier.size(20.dp)) else Box(Modifier.size(20.dp)) },
                enabled = enabled,
                modifier = Modifier.semantics {
                    role = Role.Checkbox
                    toggleableState = ToggleableState(on)
                },
            )
            // There is no room for all of it in the header.
            if (track.name.isNotEmpty()) {
                Text(
                    track.name, Modifier.padding(horizontal = 12.dp, vertical = 8.dp).widthIn(max = 240.dp),
                    color = Palette.Dim, style = MaterialTheme.typography.labelMedium,
                )
            }
            if (track.kind != Kind.Audio) option(R.string.menu_visible, TrackFlag.Visible, track.visible)
            if (track.isHeard) option(R.string.menu_muted, TrackFlag.Muted, track.muted)
            option(R.string.menu_locked, TrackFlag.Locked, track.locked)
            if (track.kind == Kind.Audio) {
                // With quantizing off every sound track is already free.
                val quantized = track.subframe || !track.sampleAccurate
                option(R.string.menu_subframe, TrackFlag.Subframe, track.sampleAccurate, enabled = quantized)
            }
            HorizontalDivider(color = Palette.Line)
            DropdownMenuItem(
                text = { Text(stringResource(R.string.rename)) },
                onClick = {
                    open = false
                    naming = true
                },
                leadingIcon = { Icon(Icons.Pencil, null, Modifier.size(20.dp)) },
            )
            for ((text, by, free) in ways(row, rowCount)) {
                DropdownMenuItem(
                    text = { Text(stringResource(text)) },
                    onClick = {
                        open = false
                        vm.raiseTrack(track.id, by)
                    },
                    leadingIcon = { Icon(if (by > 0) Icons.Up else Icons.Down, null, Modifier.size(20.dp)) },
                    enabled = free,
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.menu_delete_track)) },
                onClick = {
                    open = false
                    vm.removeTrack(track, label)
                },
                leadingIcon = { Icon(Icons.Trash, null, Modifier.size(20.dp)) },
                enabled = !track.locked,
            )
        }
    }
}

@Composable
private fun Switch(vm: EditorViewModel, track: TrackView, flag: TrackFlag, description: String, modifier: Modifier) {
    val on = when (flag) {
        TrackFlag.Visible -> track.visible
        TrackFlag.Locked -> track.locked
        TrackFlag.Muted -> track.muted
        TrackFlag.Subframe -> track.subframe
    }
    val icon: ImageVector = when (flag) {
        TrackFlag.Visible -> if (on) Icons.Eye else Icons.EyeOff
        TrackFlag.Muted -> if (on) Icons.Muted else Icons.Speaker
        else -> if (on) Icons.Lock else Icons.Unlock
    }
    // What differs from a fresh track stands out; everything normal stays quiet.
    val changed = on != (flag == TrackFlag.Visible)
    Box(
        modifier.fillMaxSize().testTag("${flag.name.lowercase()} ${track.id}")
            .toggleable(on, role = Role.Switch) { vm.setTrack(track.id, flag, it) }
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(20.dp), tint = if (changed) Palette.Ink else Palette.Dim) }
}
