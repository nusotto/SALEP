package app.salep.editor.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import app.salep.editor.R
import app.salep.editor.core.ProjectView
import app.salep.editor.core.canvasSize
import app.salep.editor.ui.MAX_EDGE
import app.salep.editor.ui.aspect
import app.salep.editor.ui.aspects
import app.salep.editor.ui.edge
import app.salep.editor.ui.theme.Palette
import app.salep.editor.ui.theme.Timecode

/** Gives the canvas another shape in the same resolution. */
@Composable
fun CanvasPanel(vm: EditorViewModel, view: ProjectView, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().background(Palette.Ground)) {
        PanelHead(R.string.canvas, vm::closePanel) {
            Text("${view.width} × ${view.height}", Modifier.padding(horizontal = 8.dp), color = Palette.Dim, style = Timecode)
        }
        TileGrid(Modifier.weight(1f)) { columns, tile ->
            val sizes = aspects.map { it to canvasSize(view.edge, it.first, it.second) }.filter { (_, size) -> maxOf(size.first, size.second) <= MAX_EDGE }
            TileRows(sizes, columns) { (aspect, size) ->
                Tile("${aspect.first}:${aspect.second}", view.aspect == aspect, tile, { vm.setCanvas(size.first, size.second) }) { shape(aspect) }
            }
        }
    }
}

private fun DrawScope.shape(aspect: Pair<Int, Int>) {
    drawRect(Palette.Line)
    val scale = minOf(size.width * 0.8f / aspect.first, size.height * 0.68f / aspect.second)
    val shape = Size(aspect.first * scale, aspect.second * scale)
    drawRect(Palette.Ink, Offset(center.x - shape.width / 2, center.y - shape.height / 2), shape, style = Stroke(1.5.dp.toPx()))
}
