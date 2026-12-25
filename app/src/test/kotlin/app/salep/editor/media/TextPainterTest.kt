package app.salep.editor.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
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

    private fun Bitmap.count(test: (Int) -> Boolean) = (0 until width).sumOf { x -> (0 until height).count { y -> test(getPixel(x, y)) } }

    @Test
    fun `every font has its own look and its licence`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Fonts.open(context)
        val seen = mutableSetOf<List<Int>>()
        for (font in Fonts.names) {
            assertTrue(context.assets.open("fonts/${font.id}-OFL.txt").reader().readText().contains("SIL OPEN FONT LICENSE"))
            val plain = draw(TextStyle("Şiir", size = 200, font = font.id))
            assertTrue("${font.name} looks like another", seen.add(listOf(plain.width, plain.height, plain.count { Color.alpha(it) > 128 })))
            val bold = draw(TextStyle("Şiir", size = 200, font = font.id, bold = true))
            assertTrue("${font.name} in bold", bold.count { Color.alpha(it) > 128 } > plain.count { Color.alpha(it) > 128 })
        }
    }

    @Test
    fun `an unknown font is the device's own`() {
        Fonts.open(ApplicationProvider.getApplicationContext())
        assertTrue(draw(TextStyle("Salep", font = "../gone")).sameAs(draw(TextStyle("Salep"))))
    }

    @Test
    fun `an outline runs around the letters and leaves them as they are`() {
        val plain = draw(TextStyle("Salep", size = 200))
        val lined = draw(TextStyle("Salep", size = 200, outline = 60, outlineColor = 0xFFFF0000))
        assertEquals(plain.width to plain.height, lined.width to lined.height)
        assertTrue("red around", lined.count { it == Color.RED } > 1000)
        assertTrue("white inside", plain.count { it == Color.WHITE } == lined.count { it == Color.WHITE })
        val (narrow, wide) = plain.inked() to lined.inked()
        assertTrue("$wide around $narrow", narrow.first - wide.first in 9..16 && wide.last - narrow.last in 9..16)
    }

    @Test
    fun `a shadow falls down to the right however finely it is drawn`() {
        val style = TextStyle("Salep", size = 200, shadow = 0xFF0000FF)
        val plain = draw(TextStyle("Salep", size = 200))
        fun reach(scale: Int) = draw(style, scale).run {
            assertTrue(count { Color.blue(it) > 200 && Color.red(it) < 40 && Color.alpha(it) > 60 } > 100)
            inked().last / scale - plain.inked().last
        }
        assertTrue("${reach(1)}", reach(1) in 6..40)
        assertTrue("${reach(1)} and ${reach(2)}", reach(2) in reach(1) - 3..reach(1) + 3)
        val lined = draw(style.copy(outline = 60, outlineColor = 0xFFFF0000))
        assertTrue("it lies beneath the outline", lined.count { it == Color.RED } > 1000)
    }

    @Test
    fun `letters that are not written yet have neither outline nor shadow`() {
        val style = TextStyle("Salep", outline = 60, outlineColor = 0xFFFF0000, shadow = 0xFF0000FF)
        assertEquals(0, paintText(style, 1920, 1080, 1, 0)!!.bitmap.count { Color.alpha(it) > 0 })
    }
}
