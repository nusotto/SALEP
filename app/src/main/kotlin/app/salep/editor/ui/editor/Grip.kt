package app.salep.editor.ui.editor

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import app.salep.editor.core.CanvasBox
import app.salep.editor.core.Placement
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Where the canvas lies in the space for the preview: as large as it fits, in the middle. */
internal class Stage(width: Float, height: Float, canvasWidth: Int, canvasHeight: Int) {
    private val scale = min(width / canvasWidth, height / canvasHeight)
    val size = Size(canvasWidth * scale, canvasHeight * scale)
    val corner = Offset((width - size.width) / 2, (height - size.height) / 2)

    fun onScreen(place: Offset) = corner + place * scale

    fun onCanvas(place: Offset) = (place - corner) / scale
}

internal val CanvasBox.middle get() = Offset(left + width / 2, top + height / 2)

private fun Offset.turned(degrees: Float): Offset {
    val angle = Math.toRadians(degrees.toDouble())
    val (c, s) = cos(angle).toFloat() to sin(angle).toFloat()
    return Offset(x * c - y * s, x * s + y * c)
}

/** From the upper left corner around, as they are turned. */
internal val CanvasBox.corners: List<Offset>
    get() = listOf(-1f to -1f, 1f to -1f, 1f to 1f, -1f to 1f).map { (x, y) -> middle + Offset(x * width / 2, y * height / 2).turned(turn) }

internal fun CanvasBox.holds(place: Offset): Boolean {
    val inside = (place - middle).turned(-turn)
    return abs(inside.x) <= width / 2 && abs(inside.y) <= height / 2
}

/** What a picture under a finger can hold on to. */
enum class Hold { Across, Down, Turn }

/** Where a gesture on a picture has got to since it began at [from]. */
internal class Grip(val clip: Int, private val from: Placement) {
    private var x = 0f
    private var y = 0f
    private var zoom = 1f
    private var turn = 0f

    /** What it holds on to at the moment. */
    var holds = emptySet<Hold>()
        private set

    /** Goes on by fractions of the canvas, a factor and clockwise degrees. */
    fun move(dx: Float, dy: Float, zoom: Float, turn: Float): Placement {
        x += dx
        y += dy
        this.zoom *= zoom
        this.turn += turn
        val holds = mutableSetOf<Hold>()

        // Only what the finger changes may jump to where it holds on.
        fun near(value: Float, moved: Float, step: Int, reach: Int, hold: Hold): Int {
            val target = (value / step).roundToInt() * step
            if (moved == 0f || abs(value - target) > reach) return value.roundToInt()
            holds += hold
            return target
        }
        fun centred(value: Float, moved: Float, hold: Hold) = MIDDLE + near(value - MIDDLE, moved, FAR, PLACE_REACH, hold)
        val placement = from.copy(
            x = centred(from.x + x * 1000, x, Hold.Across),
            y = centred(from.y + y * 1000, y, Hold.Down),
            scale = (from.scale * this.zoom).roundToInt(),
            rotation = near(from.rotation + this.turn * 10, this.turn, QUARTER, TURN_REACH, Hold.Turn),
        )
        this.holds = holds
        return placement
    }
}

/** In thousandths of the canvas. */
internal const val MIDDLE = 500
private const val PLACE_REACH = 10

/** There is nothing but the middle to hold on to. */
private const val FAR = 1_000_000

/** In tenths of a degree. */
internal const val QUARTER = 900
private const val TURN_REACH = 40
