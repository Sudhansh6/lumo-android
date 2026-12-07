package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Test

class TestDataCleanupTest {
    @Test fun onlyTheLinesDeviceTestsTypedAreRemoved() {
        val source = "@2026-11-19\nBuy milk\n[Test] e2e note 1234\n![voice](notes/voice/a.m4a)\n  [Test] indented\nA line mentioning [Test] mid-way\n@2026-11-18\nYesterday\n"
        val cleaned = TestData.withoutTestLines(Journal.parse(source)).serialize()
        assertEquals("@2026-11-19\nBuy milk\n![voice](notes/voice/a.m4a)\nA line mentioning [Test] mid-way\n@2026-11-18\nYesterday\n", cleaned)
    }

    @Test fun aJournalWithoutTestLinesIsUntouched() {
        val journal = Journal.parse("@2026-11-19\nBuy milk\n\n- [ ] call Priya\n")
        assertEquals(journal, TestData.withoutTestLines(journal))
    }
}
