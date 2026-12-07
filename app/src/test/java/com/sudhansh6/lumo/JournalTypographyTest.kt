package com.sudhansh6.lumo

import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** DES-6: the journal's reading-comfort type and spacing (docs/DESIGN_TOKENS.md, Notes). Invented text. */
class JournalTypographyTest {
    private val density = Density(1f, 1f)

    @Test fun bodyIsSeventeenOnTwentySixWithBodyTracking() {
        assertEquals(17.sp, NoteType.body.fontSize)
        assertEquals(26.sp, NoteType.body.lineHeight)
        assertEquals(LumoType.body.letterSpacing, NoteType.body.letterSpacing)
        assertEquals(LumoSpace.small, NoteType.blockGap * 2)
        assertEquals(22f, NoteType.listIndent.value)
    }

    @Test fun headingsHaveRoomAndBindToWhatFollows() {
        listOf(1 to NoteType.h1, 2 to NoteType.h2, 3 to NoteType.h3).forEach { (depth, span) ->
            val line = NoteType.headingLine(depth).value
            assertTrue("h$depth line $line", line >= NoteType.body.lineHeight.value && line >= span.fontSize.value * 1.25f)
        }
        val annotated = annotateJournal(JournalParser.render("# [Test] Trip\n[Test] Packing list"), density)
        val heading = annotated.paragraphStyles.first { it.item.lineHeight == NoteType.headingLine(1) }
        assertEquals(LineHeightStyle.Alignment.Bottom, heading.item.lineHeightStyle?.alignment)
    }

    @Test fun blankLinesRulesAndListsUseTheTokens() {
        val styles = annotateJournal(JournalParser.render("[Test] one\n\n[Test] two\n---\n- [Test] item"), density).paragraphStyles.map { it.item }
        assertTrue("paragraph gap", styles.any { it.lineHeight == NoteType.paragraphGap })
        assertTrue("rule = 16 dp + 16 dp", styles.any { it.lineHeight == 32.sp })
        // Depth d indents d × 22 dp; wrapped lines hang one marker width (16 dp) further.
        val list = styles.mapNotNull { it.textIndent }.filter { it.restLine.value - it.firstLine.value == NoteType.markerWidth.value }
        assertTrue("list indent: $styles", list.isNotEmpty() && list.all { it.firstLine.value % NoteType.listIndent.value == 0f })
        val nested = annotateJournal(JournalParser.render("- [Test] a\n  - [Test] b"), density).paragraphStyles.mapNotNull { it.item.textIndent }
        assertTrue("nested level adds 22 dp: $nested", nested.map { it.firstLine.value }.distinct().sorted().zipWithNext().any { (a, b) -> b - a == 22f })
    }

}
