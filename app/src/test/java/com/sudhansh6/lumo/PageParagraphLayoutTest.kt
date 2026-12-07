package com.sudhansh6.lumo

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Test

class PageParagraphLayoutTest {
    @Test fun blankBeforeAStyledLineLaysOutInReadingAndEditingMode() {
        // Use the same Compose normalizer as MultiParagraphIntrinsics; building an AnnotatedString
        // alone does not exercise it. All fixtures are invented, never lifted from a note or log.
        val normalize = Class.forName("androidx.compose.ui.text.AnnotatedStringKt").getMethod(
            "normalizedParagraphStyles", AnnotatedString::class.java, ParagraphStyle::class.java
        )
        for (hide in listOf(true, false)) for (sample in listOf("\n# Heading", "Text\n\n- item\n\n> quote\n---\n")) {
            val text = annotateJournal(JournalParser.render(sample), Density(1f), hide)
            val ranges = normalize.invoke(null, text, ParagraphStyle()) as List<*>
            var end = 0
            for (range in ranges.filterIsInstance<AnnotatedString.Range<*>>()) {
                assertEquals(end, range.start)
                end = range.end
            }
            assertEquals(text.length, end)
        }
    }
}
