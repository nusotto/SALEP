package app.salep.editor.ui.editor

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import app.salep.editor.core.TransitionKind
import app.salep.editor.core.TransitionKind.*
import kotlin.math.PI
import kotlin.math.sin

/** Draws a transition half done, small: [old] is the clip that goes and [new] the one that comes. */
internal fun DrawScope.transition(kind: TransitionKind?, old: Color, new: Color) {
    val (w, h) = size
    val half = Size(w / 2, h / 2)
    drawRect(old)
    when (kind) {
        null -> drawRect(new, Offset(w / 2, 0f), Size(w / 2, h))
        Crossfade -> drawRect(Brush.horizontalGradient(0.15f to old, 0.85f to new))
        FadeBlack -> drawRect(Brush.horizontalGradient(0.05f to old, 0.42f to Color.Black, 0.58f to Color.Black, 0.95f to new))
        FadeWhite -> drawRect(Brush.horizontalGradient(0.05f to old, 0.42f to Color.White, 0.58f to Color.White, 0.95f to new))
        Blur -> {
            drawRect(Brush.radialGradient(listOf(new, new.copy(alpha = 0f)), Offset(w * 0.66f, h * 0.45f), h * 0.6f))
            drawRect(Brush.radialGradient(listOf(new, new.copy(alpha = 0f)), Offset(w * 0.3f, h * 0.6f), h * 0.45f))
        }
        // Two pictures with an edge between them that travel together, or only the edge.
        PushLeft, WipeLeft -> edge(kind == PushLeft, new, Offset(w / 2, 0f), Size(w / 2, h), Offset(-1f, 0f))
        PushRight, WipeRight -> edge(kind == PushRight, new, Offset.Zero, Size(w / 2, h), Offset(1f, 0f))
        PushUp, WipeUp -> edge(kind == PushUp, new, Offset(0f, h / 2), Size(w, h / 2), Offset(0f, -1f))
        PushDown, WipeDown -> edge(kind == PushDown, new, Offset.Zero, Size(w, h / 2), Offset(0f, 1f))
        Circle -> drawCircle(new, h * 0.34f)
        Clock -> drawArc(new, -90f, 130f, useCenter = true, topLeft = Offset(-w / 2, -h / 2 - w / 2), size = Size(2 * w, 2 * h + w))
        Door -> {
            drawRect(new, Offset(w * 0.28f, 0f), Size(w * 0.44f, h))
            for (x in listOf(0.2f, 0.8f)) drawCircle(new, h * 0.05f, Offset(w * x, h / 2))
        }
        Blinds -> repeat(4) { drawRect(new, Offset(0f, h * it / 4), Size(w, h * (0.19f - 0.04f * it))) }
        Zoom -> {
            for (i in 1..3) drawRect(lerp(old, new, i / 3f), Offset(w * i * 0.11f, h * i * 0.11f), size * (1 - i * 0.22f))
        }
        Spin -> rotate(30f) { drawRect(new, center - Offset(half.width / 2, half.height / 2), half) }
        Pixelate -> grid(6, 3) { x, y -> if ((x * 5 + y * 3) % 7 < x * 7 / 6) new else null }
        Dissolve -> grid(18, 10) { x, y -> if ((x * 37 + y * 61 + x * y * 7) % 18 < x) new else null }
        Bounce -> {
            drawRect(new, Offset(w * 0.25f, h * 0.12f), Size(w / 2, h * 0.48f))
            for (i in 0..1) drawLine(new, Offset(w * 0.4f, h * (0.75f + 0.12f * i)), Offset(w * 0.6f, h * (0.75f + 0.12f * i)), h * 0.05f)
        }
        Jelly -> drawPath(
            Path().apply {
                fun x(y: Float) = w / 2 + w * 0.09f * sin(y / h * 2 * PI.toFloat())
                moveTo(w, 0f)
                for (i in 0..24) lineTo(x(h * i / 24), h * i / 24)
                lineTo(w, h)
                close()
            },
            new,
        )
        Melt -> drawPath(
            Path().apply {
                moveTo(0f, 0f)
                val ends = listOf(0.45f, 0.75f, 0.35f, 0.62f, 0.5f)
                ends.forEachIndexed { i, end ->
                    val (from, to) = w * i / ends.size to w * (i + 1) / ends.size
                    lineTo(from, h * 0.2f)
                    cubicTo(from, h * end * 1.3f, to, h * end * 1.3f, to, h * 0.2f)
                }
                lineTo(w, 0f)
                close()
            },
            new,
        )
        Blink -> {
            drawRect(Color.Black)
            drawPath(
                Path().apply {
                    moveTo(w * 0.08f, h / 2)
                    quadraticTo(w / 2, -h * 0.15f, w * 0.92f, h / 2)
                    quadraticTo(w / 2, h * 1.15f, w * 0.08f, h / 2)
                },
                new,
            )
            drawCircle(Color.Black, h * 0.14f)
        }
    }
}

/** The new picture on its side, and an arrow the way things go; in a push both have one. */
private fun DrawScope.edge(push: Boolean, new: Color, at: Offset, area: Size, way: Offset) {
    drawRect(new, at, area)
    val far = Offset(size.width * 0.25f * way.x, size.height * 0.25f * way.y)
    if (push) {
        arrow(Color.Black, center - far, way)
        arrow(new, center + far, way)
    } else {
        val along = Offset(way.y, way.x)
        val reach = maxOf(size.width, size.height)
        drawLine(Color.Black, center - along * reach, center + along * reach, size.height * 0.05f)
        arrow(new, center + far, way)
    }
}

private fun DrawScope.arrow(color: Color, at: Offset, way: Offset) {
    val long = size.height * 0.11f
    val side = Offset(way.y, way.x) * long
    val tip = at + way * long
    for (end in listOf(tip - way * long + side, tip - way * long - side)) drawLine(color, end, tip, size.height * 0.05f)
}

private fun DrawScope.grid(columns: Int, rows: Int, colour: (Int, Int) -> Color?) {
    val cell = Size(size.width / columns, size.height / rows)
    clipRect {
        for (x in 0 until columns) for (y in 0 until rows) {
            colour(x, y)?.let { drawRect(it, Offset(x * cell.width, y * cell.height), Size(cell.width + 0.5f, cell.height + 0.5f)) }
        }
    }
}
