package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AskTextTest {
    @Test fun `bullets, bold and paragraphs read as structure, not markup`() {
        val text = AskText.format("Two options.\n\n- **Keep** it\n* Remove it\n1. Undo later").text
        assertTrue(text.contains("•  Keep it"))
        assertTrue(text.contains("•  Remove it"))
        assertTrue(text.contains("1. Undo later"))
        assertFalse(text.contains("**"))
    }

    @Test fun `plain text stays as written`() {
        assertEquals("Done.", AskText.format("Done.").text)
    }
}
