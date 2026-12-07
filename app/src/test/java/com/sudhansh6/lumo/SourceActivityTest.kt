package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R10: the live reading view keeps short stage lines per source and stops saying "reading" when the run ends. */
class SourceActivityTest {
    @Test fun aRunCollectsStagesAndEnds() {
        SourceActivity.start(listOf("w-test"))
        listOf("Opening example.invalid", "Opening example.invalid", "Found 3 rows · scrolling for more").forEach { SourceActivity.step("w-test", it) }
        repeat(10) { SourceActivity.step("w-test", "Pass $it") }
        val run = SourceActivity.runs.value.getValue("w-test")
        assertTrue(run.running)
        assertEquals(8, run.lines.size)
        assertEquals("Pass 9", run.lines.last())
        SourceActivity.end(listOf("w-test"))
        assertFalse(SourceActivity.runs.value.getValue("w-test").running)
        SourceActivity.start(listOf("w-test"))
        assertTrue("A new run starts empty", SourceActivity.runs.value.getValue("w-test").lines.isEmpty())
    }
}
