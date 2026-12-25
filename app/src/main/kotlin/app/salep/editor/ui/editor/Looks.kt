package app.salep.editor.ui.editor

import app.salep.editor.R
import app.salep.editor.core.TextStyle

/** A ready-made look for titles. */
internal class Look(val name: Int, private val style: TextStyle) {
    /** Everything but what is said, how large, and to which side. */
    fun on(text: TextStyle) = style.copy(text = text.text, size = text.size, align = text.align)
}

private fun look(
    name: Int, font: String = "", color: Long = WHITE, box: Long = 0, bold: Boolean = false, italic: Boolean = false,
    outline: Int = 0, outlineColor: Long = 0, shadow: Long = 0,
) = Look(name, TextStyle("", 0, color, box, bold, italic, font = font, outline = outline, outlineColor = outlineColor, shadow = shadow))

private const val WHITE = 0xFFFFFFFF
private const val BLACK = 0xFF000000

internal val looks = listOf(
    look(R.string.look_plain),
    look(R.string.look_shadow, bold = true, shadow = 0xCC000000),
    look(R.string.look_outline, bold = true, outline = 70, outlineColor = BLACK),
    look(R.string.look_subtitle, box = 0x99000000),
    look(R.string.look_label, font = "montserrat", color = BLACK, box = WHITE, bold = true),
    look(R.string.look_poster, font = "anton", color = 0xFFF6D34B, outline = 50, outlineColor = BLACK),
    look(R.string.look_headline, font = "bebas", shadow = 0xCC000000),
    look(R.string.look_elegant, font = "playfair", italic = true),
    look(R.string.look_handwritten, font = "caveat", bold = true),
    look(R.string.look_candy, font = "lobster", color = 0xFFF06CA8, outline = 60, outlineColor = WHITE),
    look(R.string.look_retro, font = "pacifico", color = 0xFFF6D34B, outline = 60, outlineColor = 0xFFE2543E, shadow = 0x99000000),
    look(R.string.look_neon, font = "comfortaa", bold = true, outline = 35, outlineColor = 0xFFF06CA8, shadow = 0xFFF06CA8),
    look(R.string.look_pixel, font = "pressstart", color = 0xFF7BE07F, shadow = 0xFF14361A),
)
