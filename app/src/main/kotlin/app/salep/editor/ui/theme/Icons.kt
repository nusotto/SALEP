package app.salep.editor.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The app's own line icons on a 24-unit grid; no icon library is shipped. */
object Icons {
    val Back = line("M15 5l-7 7 7 7")
    val Forward = line("M9 5l7 7-7 7")
    val Up = line("M12 19V6M6 11l6-6 6 6")
    val Down = line("M12 5v13M6 13l6 6 6-6")
    val Minus = line("M5 12h14")
    val Plus = line("M12 5v14M5 12h14")
    val Undo = line("M8 5L4 9l4 4M4 9h10a5 5 0 0 1 0 10h-3")
    val Redo = line("M16 5l4 4-4 4M20 9H10a5 5 0 0 0 0 10h3")
    val Play = solid("M8 5.5v13l10.5-6.5z")
    val Pause = solid("M7 5.5h3.5v13H7zM13.5 5.5H17v13h-3.5z")
    val Grid = line("M4 6v12M9.33 6v12M14.66 6v12M20 6v12M4 6h16M4 18h16")
    val Split = line("M12 4v16M8 8H4v8h4M16 8h4v8h-4")
    val Transition = line("M4 6.5l8 5.5-8 5.5zM20 6.5L12 12l8 5.5z")
    val Trash = line("M5 7h14M10 7V5h4v2M7 7l1 12h8l1-12")
    val Pencil = line("M5 19l1-4L16 5l3 3L9 18z")
    val StepBack = line("M14 7l-5 5 5 5M18 7v10")
    val StepForward = line("M10 7l5 5-5 5M6 7v10")
    val Picture = line("M4 6h16v12H4zM4 15l4-4 4 4 3-3 5 4")
    val Text = line("M6 7V5h12v2M12 5v14M9.5 19h5")
    val Sound = line("M9 17V6l10-2v11M9 17a2.5 2.5 0 1 1-5 0 2.5 2.5 0 0 1 5 0M19 15a2.5 2.5 0 1 1-5 0 2.5 2.5 0 0 1 5 0")
    val Track = line("M4 7h16M4 12h9M4 17h9M18 14v6M15 17h6")
    val Eye = line("M3 12s3.5-6 9-6 9 6 9 6-3.5 6-9 6-9-6-9-6zM14.5 12a2.5 2.5 0 1 1-5 0 2.5 2.5 0 0 1 5 0")
    val EyeOff = line("M4 4l16 16M9.5 6.4A9.6 9.6 0 0 1 12 6c5.500 0 9 6 9 6a16 16 0 0 1-2.700 3.300M6.300 8A15.500 15.500 0 0 0 3 12s3.500 6 9 6c1.300 0 2.500-.3 3.500-.8")
    val Lock = line("M6 11h12v8H6zM8.500 11V8a3.500 3.500 0 0 1 7 0v3")
    val Unlock = line("M6 11h12v8H6zM8.500 11V8a3.500 3.500 0 0 1 6.800-1.200")
    val Speaker = line("M4 10v4h3.500L12 18V6L7.500 10zM15.500 9a4.200 4.200 0 0 1 0 6M18 6.500a8 8 0 0 1 0 11")
    val Muted = line("M4 10v4h3.500L12 18V6L7.500 10zM16 10l4 4M20 10l-4 4")
    val Check = line("M5 12.500l4.500 4.500L19 7.500")
    val Handle = line("M8 9h8M8 12h8M8 15h8")
    val Share = line("M12 15V4M8 8l4-4 4 4M5 13v6h14v-6")
    val More = solid("M13.300 6a1.300 1.300 0 1 1-2.600 0 1.300 1.300 0 0 1 2.600 0M13.300 12a1.300 1.300 0 1 1-2.600 0 1.300 1.300 0 0 1 2.600 0M13.300 18a1.300 1.300 0 1 1-2.600 0 1.300 1.300 0 0 1 2.600 0")
    val Speed = line("M5.500 18a8.500 8.500 0 1 1 13 0M12 13.500l3.800-4.300M13 13.500a1 1 0 1 1-2 0 1 1 0 0 1 2 0")
    val Copy = line("M9 9h10v10H9zM15 9V5H5v10h4")
    val Freeze = line("M12 4v16M5.100 8l13.800 8M18.900 8L5.100 16M10 5.500l2 2 2-2M10 18.500l2-2 2 2")
    val Detach = line("M4 5h16v6H4zM5 16v2M8.500 14.500v5M12 15.500v3M15.500 14v6M19 16v2")
    val Magnet = line("M6 5v7a6 6 0 0 0 12 0V5h-4v7a2 2 0 0 1-4 0V5zM6 8.500h4M14 8.500h4")
    val Layer = line("M12 4l8 4.500-8 4.500-8-4.500zM4 13l8 4.500 8-4.500")
    val Place = line("M4 9V4h5M15 4h5v5M20 15v5h-5M9 20H4v-5M12 9v6M9 12h6")
    val Key = line("M12 4.500l6.500 7.500-6.500 7.500L5.500 12z")
    val KeyOn = solid("M12 4.500l6.500 7.500-6.500 7.500L5.500 12z")
    val Canvas = line("M4 7h16v10H4zM8 3h8M8 21h8")
    val Motion = line("M3 8h6M3 12h4M3 16h6M12 6h9v12h-9z")
    val Sticker = line("M13 21a9 9 0 1 1 8-8zM13 21v-4a4 4 0 0 1 4-4h4M9 10v.5M15 10v.5")
    val Crop = line("M7 3v14h14M3 7h14v14")
    val Wave = line("M4 10v4M8 7v10M12 4v16M16 8v8M20 10v4")
    val Damaged = line("M12 4.500L3.500 19h17zM12 10v4.500M12 16.800v.2")

    private fun line(path: String) = icon(path, filled = false)

    private fun solid(path: String) = icon(path, filled = true)

    private fun icon(path: String, filled: Boolean) =
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .addPath(
                pathData = addPathNodes(path),
                fill = if (filled) SolidColor(Color.Black) else null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = if (filled) 1f else 1.6f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            .build()
}
