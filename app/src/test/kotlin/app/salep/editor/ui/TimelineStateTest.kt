package app.salep.editor.ui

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
}
