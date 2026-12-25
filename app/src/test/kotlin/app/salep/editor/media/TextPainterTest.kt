package app.salep.editor.media

import android.graphics.Bitmap
import android.graphics.Color
import app.salep.editor.core.Align
import app.salep.editor.core.TextStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TextPainterTest {
    private fun draw(style: TextStyle, scale: Int = 1) = paintText(style, 1920, 1080, scale)!!.bitmap

    /** The outermost columns with anything in them. */
    private fun Bitmap.inked(rows: IntRange = 0 until height): IntRange {
        val columns = (0 until width).filter { x -> rows.any { y -> Color.alpha(getPixel(x, y)) > 40 } }
        return columns.first()..columns.last()
    }

    @Test
    fun `letters have the size and colour they were given`() {
        val small = draw(TextStyle("Salep", size = 50))
        val large = draw(TextStyle("Salep", size = 100, color = 0xFFFF0000))
        assertTrue("${small.height} and ${large.height}", large.height in small.height * 19 / 10..small.height * 21 / 10)
        val red = (0 until large.width).any { x -> large.getPixel(x, large.height / 2) == Color.RED }
        assertTrue(red)
        assertEquals(0, Color.alpha(large.getPixel(0, 0)))
    }

    @Test
    fun `finer drawing keeps the proportions`() {
        val style = TextStyle("Boğaz'da bir gün", background = 0xFF000000)
        val (one, two) = draw(style) to draw(style, scale = 2)
        assertTrue("${one.width} and ${two.width}", two.width in one.width * 2 - 6..one.width * 2 + 6)
        assertTrue(two.height in one.height * 2 - 6..one.height * 2 + 6)
    }

    @Test
    fun `enlarging changes neither the lines nor their size`() {
        val canvases = listOf(1920 to 1080, 1080 to 1920, 3840 to 2160, 2160 to 3840)
        val texts = listOf("Bir fincan sıcak salep ve bir akşam", List(8) { "Satır $it" }.joinToString("\n"))
        for ((width, height) in canvases) for (text in texts) for (size in listOf(80, 300)) {
            fun shown(scale: Int) = paintText(TextStyle(text, size = size), width, height, scale)!!.run {
                assertTrue(bitmap.width <= 4096 && bitmap.height <= 4096)
                bitmap.width / detail to bitmap.height / detail
            }
            val plain = shown(1)
            for (scale in listOf(2, 4)) {
                val fine = shown(scale)
                val what = "$text at $size on $width × $height, $scale times finer: $plain and $fine"
                assertEquals(what, plain.first, fine.first, 2f)
                assertEquals(what, plain.second, fine.second, 2f)
            }
        }
    }

    @Test
    fun `long text wraps inside the canvas`() {
        val bitmap = draw(TextStyle("Bir fincan sıcak salep, üstünde tarçın, yanında kısa bir film ve uzun bir akşam"))
        assertTrue("${bitmap.width}", bitmap.width <= 1920)
        assertTrue("several lines", bitmap.height > 2 * 1080 * 80 / 1000)
    }

    @Test
    fun `short lines sit where they are aligned`() {
        fun lastLine(align: Align) = draw(TextStyle("uzun bir satır\nkısa", align = align)).let {
            it.inked(it.height * 3 / 5 until it.height) to it.width
        }
        val (start, width) = lastLine(Align.Start)
        val (center, _) = lastLine(Align.Center)
        val (end, _) = lastLine(Align.End)
        assertTrue(start.last < width / 2)
        assertTrue(end.first > width / 2)
        assertTrue("$center in $width", (center.first + center.last) / 2 in width * 9 / 20..width * 11 / 20)
    }

    @Test
    fun `the box reaches around the text`() {
        val bitmap = draw(TextStyle("Salep", background = 0xFF0000FF))
        assertEquals(Color.BLUE, bitmap.getPixel(bitmap.width / 2, 1))
        assertEquals(Color.BLUE, bitmap.getPixel(1, bitmap.height / 2))
    }

    @Test
    fun `half written text is in its place already`() {
        val style = TextStyle("Şeker 🍬 ve\nsalep", background = 0xFF0000FF)
        val whole = paintText(style, 1920, 1080, 1)!!.bitmap
        fun written(letters: Int) = paintText(style, 1920, 1080, 1, letters)!!.bitmap
        fun same(a: Bitmap, b: Bitmap, x: IntRange, y: IntRange) = x.all { i -> y.all { j -> a.getPixel(i, j) == b.getPixel(i, j) } }
        val (across, down) = (0 until whole.width) to (0 until whole.height)
        val upper = 0 until whole.height * 2 / 5
        // Up to the sweet, which is one character of two halves.
        val line = written(10)
        assertEquals(whole.width to whole.height, line.width to line.height)
        assertTrue("the first line is there", same(line, whole, across, upper))
        assertTrue("the second is not", !same(line, whole, across, down))
        assertTrue("its box is empty", same(line, written(0), across, whole.height * 3 / 5 until whole.height))
        assertTrue("all is there", same(written(16), whole, across, down))
        assertTrue("letters come one by one", !same(written(1), written(2), across, upper))
    }

    @Test
    fun `nothing to draw gives nothing`() {
        assertNull(paintText(TextStyle("  \n"), 1920, 1080, 1))
    }

    @Test
    fun `huge text stays within what a GPU can hold`() {
        val bitmap = draw(TextStyle("SALEP\nSALEP\nSALEP\nSALEP", size = 1000), scale = 4)
        assertTrue(bitmap.width <= 4096 && bitmap.height <= 4096)
    }
}
