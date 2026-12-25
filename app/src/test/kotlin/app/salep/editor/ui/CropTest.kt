package app.salep.editor.ui

import app.salep.editor.core.Crop
import app.salep.editor.ui.editor.Side
import app.salep.editor.ui.editor.Side.Bottom
import app.salep.editor.ui.editor.Side.Left
import app.salep.editor.ui.editor.Side.Right
import app.salep.editor.ui.editor.Side.Top
import app.salep.editor.ui.editor.dragged
import app.salep.editor.ui.editor.largest
import app.salep.editor.ui.editor.sidesNear
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CropTest {
    private val all = Side.entries.toSet()

    @Test
    fun `a finger takes the sides it is near, or the whole`() {
        val crop = Crop(100, 100, 100, 100)
        assertEquals(setOf(Left), crop.sidesNear(110f, 500f, 60f, 60f))
        assertEquals(setOf(Right, Bottom), crop.sidesNear(870f, 930f, 60f, 60f))
        assertEquals(all, crop.sidesNear(500f, 500f, 60f, 60f))
        assertEquals("beside it", emptySet<Side>(), Crop(500, 0, 0, 0).sidesNear(100f, 500f, 60f, 60f))
        // In a narrow rest the nearer side counts.
        assertEquals(setOf(Right), Crop(450, 0, 450, 0).sidesNear(530f, 500f, 60f, 60f))
    }

    @Test
    fun `sides move alone and leave something`() {
        assertEquals(Crop(left = 200), Crop().dragged(setOf(Left), 200f, 50f, null))
        assertEquals(Crop(right = 100, bottom = 50), Crop().dragged(setOf(Right, Bottom), -100f, -50f, null))
        assertEquals(Crop(left = 950), Crop().dragged(setOf(Left), 5000f, 0f, null))
        assertEquals(Crop(), Crop(top = 100).dragged(setOf(Top), 0f, -500f, null))
    }

    @Test
    fun `the whole moves as far as there is picture`() {
        assertEquals(Crop(150, 100, 50, 100), Crop(100, 100, 100, 100).dragged(all, 50f, 0f, null))
        assertEquals(Crop(200, 0, 0, 200), Crop(100, 100, 100, 100).dragged(all, 900f, -900f, null))
    }

    @Test
    fun `proportions stay when they are chosen`() {
        assertEquals(Crop(250, 0, 250, 0), largest(0.5f))
        assertEquals(Crop(0, 250, 0, 250), largest(2f))
        for (sides in listOf(setOf(Left), setOf(Top), setOf(Right, Bottom), setOf(Left, Top), setOf(Left, Bottom))) {
            for (by in listOf(-300f, -40f, 40f, 300f, 2000f)) {
                val crop = largest(0.5f).dragged(sides, by, by, 0.5f)
                val (w, h) = 1000 - crop.left - crop.right to 1000 - crop.top - crop.bottom
                assertEquals("$sides by $by: $crop", 0.5, w / h.toDouble(), 0.02)
                assertTrue("$crop", listOf(crop.left, crop.top, crop.right, crop.bottom).all { it in 0..950 } && w >= 50 && h >= 50)
            }
        }
        // The other corner stays where it is.
        assertEquals(Crop(250, 0, 350, 200), largest(0.5f).dragged(setOf(Right, Bottom), -100f, 0f, 0.5f))
    }
}
