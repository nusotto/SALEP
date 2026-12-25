package app.salep.editor.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.salep.editor.R
import app.salep.editor.core.ClipView
import app.salep.editor.core.CycleKind
import app.salep.editor.core.Motion
import app.salep.editor.core.MoveKind
import app.salep.editor.core.ProjectView
import app.salep.editor.core.SAMPLE_RATE
import app.salep.editor.ui.label
import app.salep.editor.ui.theme.Palette

/** When a clip moves by itself. */
enum class Part(val label: Int) { Enter(R.string.motion_enter), Leave(R.string.motion_leave), Cycle(R.string.motion_cycle) }

internal fun Motion.len(part: Part): Long? = when (part) {
    Part.Enter -> enter?.len
    Part.Leave -> leave?.len
    Part.Cycle -> cycle?.len
}

/** The most that makes sense; the core allows no more either. */
private fun longest(part: Part, view: ProjectView, clip: ClipView): Long {
    val whole = view.rate.sampleToFrame(clip.endSample) - view.rate.sampleToFrame(clip.startSample)
    return if (part == Part.Cycle) view.rate.sampleToFrame(10 * SAMPLE_RATE) else whole.coerceAtMost(view.rate.sampleToFrame(3 * SAMPLE_RATE))
}

/** Whether a transition at that end shows in place of what is set here. */
private fun hidden(part: Part, view: ProjectView, clip: ClipView): Boolean {
    val clips = view.trackOf(clip.id)?.clips.orEmpty()
    return when (part) {
        Part.Enter -> clip
        Part.Leave -> clips.getOrNull(clips.indexOfFirst { it.id == clip.id } + 1)
        Part.Cycle -> null
    }?.cut?.transition != null
}

/** How a clip comes, goes, and moves about in between. The picture above shows what is picked. */
@Composable
fun MotionPanel(vm: EditorViewModel, view: ProjectView, clip: ClipView, modifier: Modifier = Modifier) {
    var part by rememberSaveable { mutableStateOf(Part.Enter) }
    val motion = clip.motion
    Column(modifier.fillMaxWidth().background(Palette.Ground)) {
        PanelHead(R.string.motion, vm::closePanel)
        Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
            Choices { for (it in Part.entries) Choice(stringResource(it.label), part == it) { part = it } }
        }
        if (hidden(part, view, clip)) {
            Text(
                stringResource(R.string.motion_hidden), Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                color = Palette.Dim, style = MaterialTheme.typography.bodyMedium,
            )
        }
        TileGrid(Modifier.weight(1f)) { columns, tile ->
            val none = stringResource(R.string.none)
            if (part == Part.Cycle) {
                TileRows(listOf(null) + CycleKind.entries, columns) { kind ->
                    Tile(kind?.let { stringResource(it.label) } ?: none, motion.cycle?.kind == kind, tile, { vm.setCycle(kind) }) { motion(cycle(kind)) }
                }
            } else {
                val leaving = part == Part.Leave
                val now = (if (leaving) motion.leave else motion.enter)?.kind
                val kinds = MoveKind.entries.filter { it != MoveKind.Type || clip.style != null }
                TileRows(listOf(null) + kinds, columns) { kind ->
                    Tile(kind?.let { stringResource(it.label(leaving)) } ?: none, now == kind, tile, { vm.setMove(part, kind) }) {
                        motion(move(kind, if (leaving) -1f else 1f))
                    }
                }
            }
        }
        LengthRow(
            R.string.motion_length, motion.len(part), longest(part, view, clip), view.rate,
            onChange = { vm.stretchMotion(part, it) }, onDone = { vm.finishMotion(part) },
        )
    }
}

/** A little picture on a tile: where it is, in tiles from the middle, and how strong. */
private class Ghost(val alpha: Float, val x: Float = 0f, val y: Float = 0f, val scale: Float = 1f, val turn: Float = 0f, val narrow: Float = 1f)

/** Coming, with a [way] of 1, it ends in its place; going it begins there. Time runs from left to right. */
private fun move(kind: MoveKind?, way: Float): List<Ghost> {
    if (kind == null) return emptyList()
    val away = if (way > 0) listOf(1f, 0.5f, 0f) else listOf(0f, 0.5f, 1f)
    val ghosts = away.mapIndexed { i, off ->
        val alpha = 1 - off * (1.3f - 0.55f * off)
        val x = 0.3f * (i - 1)
        fun sized(by: Float) = Ghost(alpha, x, scale = 1 + by * off, narrow = 0.6f)
        when (kind) {
            MoveKind.Fade -> sized(0f)
            MoveKind.Rise -> Ghost(alpha, y = 0.36f * off * way)
            MoveKind.Drop -> Ghost(alpha, y = -0.36f * off * way)
            MoveKind.SlideLeft -> Ghost(alpha, x = 0.4f * off * way)
            MoveKind.SlideRight -> Ghost(alpha, x = -0.4f * off * way)
            MoveKind.Grow -> sized(if (way > 0) -0.65f else 0.65f)
            MoveKind.Shrink -> sized(if (way > 0) 0.65f else -0.65f)
            MoveKind.Spin -> Ghost(alpha, x, scale = 1 - 0.3f * off, turn = -90f * off * way, narrow = 0.6f)
            MoveKind.Pop -> Ghost(alpha, x, scale = if (off == 0.5f) 1.5f else 1 - 0.65f * off, narrow = 0.6f)
            MoveKind.Type -> Ghost(1 - 0.38f * i, x = 0.18f * (i - 1), narrow = 0.35f)
        }
    }
    // What is in its place covers the rest.
    return ghosts.sortedBy { it.alpha }
}

private fun cycle(kind: CycleKind?): List<Ghost> = when (kind) {
    null -> emptyList()
    CycleKind.Pulse -> listOf(Ghost(0.35f, scale = 1.35f), Ghost(1f, scale = 0.9f))
    CycleKind.Swing -> listOf(Ghost(0.35f, turn = -16f), Ghost(1f, turn = 12f))
    CycleKind.Shake -> listOf(Ghost(0.35f, x = -0.07f, y = 0.08f), Ghost(0.35f, x = 0.07f, y = -0.1f), Ghost(1f))
    CycleKind.Float -> listOf(Ghost(0.35f, y = 0.16f), Ghost(1f, y = -0.12f))
    CycleKind.Blink -> listOf(Ghost(1f, x = -0.2f, narrow = 0.6f), Ghost(0.25f, x = 0.2f, narrow = 0.6f))
    CycleKind.Turn -> listOf(Ghost(0.25f), Ghost(0.45f, turn = 30f), Ghost(1f, turn = 60f))
}

private fun DrawScope.motion(ghosts: List<Ghost>) {
    drawRect(Palette.Line)
    for (ghost in ghosts) {
        val middle = center + Offset(ghost.x * size.width, ghost.y * size.height)
        val picture = Size(24.dp.toPx() * ghost.narrow, 16.dp.toPx()) * ghost.scale
        rotate(ghost.turn, middle) {
            drawRoundRect(
                Palette.Dim, middle - Offset(picture.width / 2, picture.height / 2), picture, CornerRadius(2.dp.toPx()), alpha = ghost.alpha,
            )
        }
    }
}
