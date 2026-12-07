package com.sudhansh6.lumo

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** QA Q16: an empty list item (e.g. from an import) draws no stray marker unless it is being edited. Invented text. */
class JournalEmptyMarkerTest {
    private val density = Density(1f, 1f)
    private fun transparent(a: AnnotatedString) = a.spanStyles.filter { it.item.color == Color.Transparent }
    /** Spans hidden by hideEmptyMarkers alone (rules are already transparent by design). */
    private fun hidden(rendered: JournalRenderedText) =
        transparent(annotateJournal(rendered, density, hideEmptyMarkers = true)) - transparent(annotateJournal(rendered, density, hideEmptyMarkers = false)).toSet()

    @Test fun emptyItemsHideTheirMarkerOutsideEditingOnly() {
        val body = "- \n- [Test] packed\n1. \n- [ ] "
        val rendered = JournalParser.render(body)
        val reading = annotateJournal(rendered, density, hideEmptyMarkers = true)
        val editing = annotateJournal(rendered, density, hideEmptyMarkers = false)
        assertEquals("text and offsets unchanged", rendered.text, reading.text)
        assertEquals(rendered.text, editing.text)
        assertTrue("editing hides no marker", transparent(editing).isEmpty())
        val lines = hidden(rendered).map { reading.text.substring(0, it.start).count { c -> c == '\n' } }.toSet()
        assertTrue("empty bullet, number and checkbox lines hidden: $lines", lines.containsAll(listOf(0, 2, 3)))
        assertFalse("a filled item keeps its marker", 1 in lines)
    }

    @Test fun rulesAndPlainTextAreUnaffected() {
        val rendered = JournalParser.render("[Test] note\n---\n[Test] more")
        assertTrue(hidden(rendered).isEmpty())
    }
}
