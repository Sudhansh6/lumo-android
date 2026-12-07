package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownParserTest {
    @Test fun parsesRequestedBlockShortcuts() {
        assertEquals(MarkdownBlockKind.HEADING, MarkdownParser.parseLine("# Heading").kind)
        assertEquals(MarkdownBlockKind.BULLET, MarkdownParser.parseLine("- item").kind)
        assertEquals(MarkdownBlockKind.TODO, MarkdownParser.parseLine("[] task").kind)
        assertEquals(MarkdownBlockKind.QUOTE, MarkdownParser.parseLine("> quote").kind)
        assertEquals("task", MarkdownParser.parseLine("[] task").content)
    }

    @Test fun recordsBoldContentWithoutChangingOffsets() {
        assertEquals(listOf(MarkdownRange(2, 6)), MarkdownParser.boldRanges("**word**"))
        assertEquals("**word**", MarkdownParser.parseLine("**word**").raw)
    }
}
