package app.salep.editor.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import app.salep.editor.core.Align
import app.salep.editor.core.TextStyle
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Every GPU takes textures of this size. */
private const val MAX_SIDE = 4096

/** Text, drawn with [detail] pixels side by side for each one of the canvas. Rust reads the fields. */
internal class DrawnText(@JvmField val bitmap: Bitmap, @JvmField val detail: Float)

/**
 * Draws text for a canvas of the given size, [scale] times finer, or as much as a texture can hold.
 * The bitmap is just large enough for the text and its box; null when there is nothing to see.
 */
internal fun paintText(style: TextStyle, canvasWidth: Int, canvasHeight: Int, scale: Int): DrawnText? {
    if (style.text.isBlank()) return null
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = style.color.toInt()
        textSize = canvasHeight * style.size / 1000f
        typeface = Typeface.create(
            Typeface.DEFAULT,
            when {
                style.bold && style.italic -> Typeface.BOLD_ITALIC
                style.bold -> Typeface.BOLD
                style.italic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            },
        )
    }
    val padding = paint.textSize * 0.3f
    val room = canvasWidth - 2 * padding
    val widest = ceil(min(Layout.getDesiredWidth(style.text, paint), room)).toInt().coerceAtLeast(1)
    val alignment = when (style.align) {
        Align.Start -> Layout.Alignment.ALIGN_NORMAL
        Align.Center -> Layout.Alignment.ALIGN_CENTER
        Align.End -> Layout.Alignment.ALIGN_OPPOSITE
    }
    fun layout(width: Int) = StaticLayout.Builder.obtain(style.text, 0, style.text.length, paint, width)
        .setAlignment(alignment).build()

    // Wrapped lines are shorter than the room they were given; the box follows the text.
    var text = layout(widest)
    val used = ceil((0 until text.lineCount).maxOf(text::getLineWidth)).toInt().coerceIn(1, widest)
    if (used < widest) text = layout(used)

    // Everything above is in pixels of the canvas, so that the lines are the same however finely
    // they are drawn.
    val width = ceil(text.width + 2 * padding)
    val height = ceil(text.height + 2 * padding)
    val detail = min(scale.toFloat(), MAX_SIDE / max(width, height))
    fun pixels(length: Float) = ceil(length * detail).toInt().coerceAtMost(MAX_SIDE)
    val bitmap = Bitmap.createBitmap(pixels(width), pixels(height), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.scale(detail, detail)
    if (style.background ushr 24 != 0L) {
        val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = style.background.toInt() }
        val corner = paint.textSize * 0.12f
        canvas.drawRoundRect(0f, 0f, width, height, corner, corner, box)
    }
    canvas.translate(padding.roundToInt().toFloat(), padding.roundToInt().toFloat())
    text.draw(canvas)
    return DrawnText(bitmap, detail)
}
