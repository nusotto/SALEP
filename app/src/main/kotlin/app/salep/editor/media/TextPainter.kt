package app.salep.editor.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance
import app.salep.editor.core.Align
import app.salep.editor.core.TextStyle
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Every GPU takes textures of this size. */
private const val MAX_SIDE = 4096

/** In letter heights. */
private const val SHADOW_AWAY = 0.05f
private const val SHADOW_BLUR = 0.08f

/** Text, drawn with [detail] pixels side by side for each one of the canvas. Rust reads the fields. */
internal class DrawnText(@JvmField val bitmap: Bitmap, @JvmField val detail: Float)

/** Leaves the room for letters that are not to be seen yet. */
private object Unwritten : CharacterStyle(), UpdateAppearance {
    override fun updateDrawState(paint: TextPaint) {
        paint.color = 0
        paint.clearShadowLayer()
    }
}

/**
 * Text as it lies on a canvas of the given size, in its pixels, so that the lines are the same
 * however finely they are drawn. Unless [letters] is negative, only that many characters show, each
 * in its final place.
 */
private class Written(style: TextStyle, canvasWidth: Int, canvasHeight: Int, letters: Int) {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = style.color.toInt()
        textSize = canvasHeight * style.size / 1000f
        typeface = Typeface.create(
            Fonts.find(style.font),
            when {
                style.bold && style.italic -> Typeface.BOLD_ITALIC
                style.bold -> Typeface.BOLD
                style.italic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            },
        )
    }
    /** Between the text and the edge of its box. */
    val padding = paint.textSize * 0.3f
    val text: StaticLayout
    val width: Float
    val height: Float

    init {
        val room = canvasWidth - 2 * padding
        val widest = ceil(min(Layout.getDesiredWidth(style.text, paint), room)).toInt().coerceAtLeast(1)
        val alignment = when (style.align) {
            Align.Start -> Layout.Alignment.ALIGN_NORMAL
            Align.Center -> Layout.Alignment.ALIGN_CENTER
            Align.End -> Layout.Alignment.ALIGN_OPPOSITE
        }
        val written = SpannableString(style.text)
        if (letters in 0 until style.text.codePointCount(0, style.text.length)) {
            val from = style.text.offsetByCodePoints(0, letters)
            written.setSpan(Unwritten, from, written.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        fun layout(width: Int) = StaticLayout.Builder.obtain(written, 0, written.length, paint, width)
            .setAlignment(alignment).build()

        // Wrapped lines are shorter than the room they were given; the box follows the text.
        val roomy = layout(widest)
        val used = ceil((0 until roomy.lineCount).maxOf(roomy::getLineWidth)).toInt().coerceIn(1, widest)
        text = if (used < widest) layout(used) else roomy
        width = ceil(text.width + 2 * padding)
        height = ceil(text.height + 2 * padding)
    }
}

/** How much of a canvas text takes with its box, in pixels; null when there is nothing to see. */
internal fun measureText(style: TextStyle, canvasWidth: Int, canvasHeight: Int): Pair<Int, Int>? {
    if (style.text.isBlank()) return null
    return Written(style, canvasWidth, canvasHeight, letters = -1).run { width.toInt() to height.toInt() }
}

/**
 * Draws text for a canvas of the given size, [scale] times finer, or as much as a texture can hold.
 * The bitmap is just large enough for the text and its box; null when there is nothing to see.
 * Unless [letters] is negative, only that many characters show, each in its final place.
 */
internal fun paintText(
    style: TextStyle,
    canvasWidth: Int,
    canvasHeight: Int,
    scale: Int,
    letters: Int = -1,
): DrawnText? {
    if (style.text.isBlank()) return null
    val written = Written(style, canvasWidth, canvasHeight, letters)
    val (width, height) = written.width to written.height
    val detail = min(scale.toFloat(), MAX_SIDE / max(width, height))
    fun pixels(length: Float) = ceil(length * detail).toInt().coerceAtMost(MAX_SIDE)
    val bitmap = Bitmap.createBitmap(pixels(width), pixels(height), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.scale(detail, detail)
    if (style.background ushr 24 != 0L) {
        val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = style.background.toInt() }
        val corner = written.paint.textSize * 0.12f
        canvas.drawRoundRect(0f, 0f, width, height, corner, corner, box)
    }
    val padding = written.padding.roundToInt().toFloat()
    canvas.translate(padding, padding)
    val paint = written.paint
    val away = paint.textSize * SHADOW_AWAY
    if (style.shadow ushr 24 != 0L) paint.setShadowLayer(paint.textSize * SHADOW_BLUR, away, away, style.shadow.toInt())
    if (style.outline > 0) {
        paint.style = Paint.Style.STROKE
        paint.strokeJoin = Paint.Join.ROUND
        // Half of it lies beneath the letters.
        paint.strokeWidth = 2 * paint.textSize * style.outline / 1000
        paint.color = style.outlineColor.toInt()
        written.text.draw(canvas)
        paint.style = Paint.Style.FILL
        paint.color = style.color.toInt()
        paint.clearShadowLayer()
    }
    written.text.draw(canvas)
    return DrawnText(bitmap, detail)
}
