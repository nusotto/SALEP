package app.salep.editor.ui

import app.salep.editor.core.ClipView
import app.salep.editor.core.Placement
import app.salep.editor.core.SAMPLE_RATE
import app.salep.editor.ui.editor.ClipDrag
import app.salep.editor.ui.editor.ClipTrim
import app.salep.editor.ui.editor.Spot
import app.salep.editor.ui.editor.TimelineState
import app.salep.editor.ui.editor.rulerStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineStateTest {
    @Test
    fun `the playhead stays in the middle at every zoom`() {
        val t = TimelineState().apply { width = 600; originSample = 123_457 }
        repeat(40) {
            assertEquals(300L, t.x(123_457))
            t.zoom(1.3f)
        }
        assertTrue(t.samplesPerPx >= 1)
        repeat(200) { t.zoom(0.5f) }
        assertTrue("two hours fit on a phone", 2 * 3600 * 48_000L / t.samplesPerPx < 1300)
    }

    @Test
    fun `slow pinches add up`() {
        val t = TimelineState()
        repeat(4) { t.zoom(2.5f) }
        val before = t.samplesPerPx
        repeat(100) { t.zoom(1.005f) }
        assertTrue("$before to ${t.samplesPerPx}", t.samplesPerPx < before)
    }

    @Test
    fun `ruler labels keep their distance and land on round times`() {
        assertEquals(1L, rulerStep(30, 200f, 144f))
        assertEquals(5L, rulerStep(30, 40f, 144f))
        assertEquals(30L, rulerStep(30, 6f, 144f))
        assertEquals(300L, rulerStep(30, 0.6f, 144f))
        assertEquals(24L, rulerStep(24, 12f, 144f))
    }

    /** Clips of a second each, one after another. Such a second is 192 pixels wide at first. */
    private fun row(count: Int) =
        List(count) { ClipView(id = it, startSample = it * SAMPLE_RATE, endSample = (it + 1) * SAMPLE_RATE, placement = Placement()) }

    private fun at(second: Long, width: Int = 1000) = TimelineState().also { it.width = width; it.originSample = second * SAMPLE_RATE }

    @Test
    fun `of a long row only a few clips are in sight`() {
        assertEquals((497..502).toList(), at(500).inSight(row(1000), beyond = 0))
        assertEquals("one more at either side", (496..503).toList(), at(500).inSight(row(1000), beyond = 192))
        assertEquals("what only touches the edge is not", (498..501).toList(), at(500, width = 768).inSight(row(1000), beyond = 0))
        assertEquals("the row ends here", (997..999).toList(), at(1000).inSight(row(1000), beyond = 0))
        assertEquals(emptyList<Int>(), at(0).inSight(emptyList(), beyond = 0))
    }

    @Test
    fun `a clip that is longer than the screen is in sight`() {
        val long = ClipView(id = 0, startSample = 0, endSample = 1000 * SAMPLE_RATE, placement = Placement())
        val next = ClipView(id = 1, startSample = 1000 * SAMPLE_RATE, endSample = 1001 * SAMPLE_RATE, placement = Placement())
        assertEquals(listOf(0), at(500).inSight(listOf(long, next), beyond = 0))
    }

    @Test
    fun `a clip under the finger counts wherever it is`() {
        val near = (497..502).toList()
        val t = at(500)
        t.clipDrag = ClipDrag(clip = 3, spot = Spot.On(1), at = 0, landing = null, length = SAMPLE_RATE)
        assertEquals(listOf(3) + near, t.inSight(row(1000), beyond = 0))
        t.clipDrag = ClipDrag(clip = 500, spot = Spot.On(1), at = 0, landing = null, length = SAMPLE_RATE)
        assertEquals(near, t.inSight(row(1000), beyond = 0))
        t.clipDrag = null
        t.trim = ClipTrim(clip = 900, end = true, at = 0, landing = 0)
        assertEquals(near + 900, t.inSight(row(1000), beyond = 0))
        assertEquals("it is on another track", emptyList<Int>(), t.inSight(row(100), beyond = 0))
    }
}
