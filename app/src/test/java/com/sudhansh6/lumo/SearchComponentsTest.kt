package com.sudhansh6.lumo

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Search is drawn with the shared v2 components and icons (A2's LumoComponents / LumoIcons). */
class SearchComponentsTest {
    @Test fun excerptCutsAtAWordWithAnEllipsis() {
        assertEquals("Short note", excerpt("  Short   note "))
        val long = "Invented trip plan with many words ".repeat(10)
        val cut = excerpt(long, max = 40)
        assertTrue(cut, cut.endsWith("\u2026") && cut.length <= 41)
        assertFalse(cut, cut.removeSuffix("\u2026").endsWith(" "))
        assertTrue(long.startsWith(cut.removeSuffix("\u2026")))
    }


}
