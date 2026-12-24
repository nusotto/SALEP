package app.salep.editor.media

import org.junit.Assert.assertEquals
import org.junit.Test

class ExporterTest {
    @Test
    fun `file names keep what a file name can hold`() {
        assertEquals("Boğaz turu", fileName("Boğaz turu"))
        assertEquals("a_b_c_ 1_2", fileName("a/b\\c: 1?2"))
        assertEquals("SALEP", fileName(" .. "))
        assertEquals("SALEP", fileName(""))
        assertEquals(80, fileName("x".repeat(300)).length)
    }
}
