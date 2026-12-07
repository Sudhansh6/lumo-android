package com.sudhansh6.lumo

import org.junit.Assert.assertFalse
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JournalTest {
    @Test fun undoWindowHidesExactlyTheTranscriptThatDeleteRemoves() {
        val body = "Morning plan\n\n![voice](voice/v1.m4a)\nTranscript line one\nline two\n\nAfter the note\n"
        val journal = Journal.parse("@2026-11-19\n$body")
        val date = java.time.LocalDate.parse("2026-11-19")
        val run = journal.parts(date).filterIsInstance<JournalPart.Text>().first { it.afterEmbedPath != null }
        val shown = withoutLeadingTranscript(run.text)
        assertFalse(shown.contains("Transcript"))
        assertTrue(shown.contains("After the note"))
        val committed = journal.removeEmbed(run.afterEmbedPath!!).sections.single().body
        assertFalse(committed.contains("Transcript"))
        assertTrue(committed.contains("After the note"))
        assertEquals("", withoutLeadingTranscript("only a transcript"))
    }

    @Test fun markdownRoundTripsWithoutChangingSectionSpacing() {
        val source = "Loose text\n\n@2026-11-05\n**Morning**\n\n- first\n\n@2026-11-06\n![voice](voice/clip.m4a)\n"
        assertEquals(source, Journal.parse(source).serialize())
    }

    @Test fun dateRolloverAddsOneHeadingAndKeepsAReadableGap() {
        val today = LocalDate.parse("2026-11-05")
        val tomorrow = today.plusDays(1)
        val journal = Journal.parse("@2026-11-05\nA line\n")
        val rolled = journal.ensureToday(tomorrow)

        assertEquals("@2026-11-05\nA line\n\n@2026-11-06\n\n", rolled.serialize())
        assertEquals(rolled, rolled.ensureToday(tomorrow))
        assertEquals(1, Regex("(?m)^@2026-11-06$").findAll(rolled.serialize()).count())
    }

    @Test fun emptyJournalCreatesAWritableTodaySection() {
        val today = LocalDate.parse("2026-11-05")
        val opened = Journal.parse("").ensureToday(today)
        val editor = opened.parts(today).filterIsInstance<JournalPart.Text>().single()
        val typed = opened.replaceTextRun(today, null, "Typed immediately")

        assertEquals("@2026-11-05\n\n", opened.serialize())
        // The body's closing newline is a terminator, not a line: the fresh writing run is empty, so the hint shows.
        assertEquals("", editor.text)
        assertEquals("@2026-11-05\nTyped immediately\n", typed.serialize())
    }

    @Test fun migrationGroupsByLocalDateAndPreservesMediaAndTranscript() {
        val day = LocalDate.parse("2026-11-05")
        val zone = ZoneId.of("UTC")
        val start = day.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
        val journal = Journal.migrate(
            listOf(
                JournalMigrationEntry("text", start, "Typed note"),
                JournalMigrationEntry("voice", start + 60_000, "Heard words", NoteKind.VOICE, "notes/voice/clip.m4a")
            ),
            zone,
            day.plusDays(1)
        )

        assertEquals(listOf(day, day.plusDays(1)), journal.sections.map { it.date })
        assertTrue(journal.serialize().contains("Typed note\n\n![voice](voice/clip.m4a)\nHeard words"))
        assertEquals(journal.serialize(), Journal.parse(journal.serialize()).serialize())
    }

    @Test fun transcriptRefreshReplacesOnlyTheUneditedPreviousTranscript() {
        val date = LocalDate.parse("2026-11-05")
        val path = "voice/clip.m4a"
        val base = Journal(sections = listOf(JournalSection(date, "![voice]($path)\n")))
        val first = base.insertTranscript(path, "Original words")
        val refreshed = first.insertTranscript(path, "Updated words", "Original words")
        val edited = first.replaceTextRun(date, path, "My edits")
        val protected = edited.insertTranscript(path, "New machine text", "Original words")

        assertEquals("![voice]($path)\nOriginal words\n", first.sections.single().body)
        assertEquals("![voice]($path)\nUpdated words\n", refreshed.sections.single().body)
        assertEquals("![voice]($path)\nMy edits\n", protected.sections.single().body)
        assertNotEquals(first, refreshed)
    }

    @Test fun enterContinuesAndStopsBulletNumberAndChecklistLists() {
        fun enter(line: String) = JournalParser.continueListOnEnter(line, "$line\n", line.length + 1)

        assertEquals("- task\n- ", enter("- task")?.text)
        assertEquals("4. task\n5. ", enter("4. task")?.text)
        assertEquals("[ ] task\n[] ", enter("[ ] task")?.text)
        assertEquals("", enter("- ")?.text)
    }

    @Test fun indentAndOutdentPreserveTheSelectedLines() {
        val indented = JournalParser.indent("a\nb", 0, 3, 1)
        val outdented = JournalParser.indent(indented.text, indented.selectionStart, indented.selectionEnd, -1)

        assertEquals("  a\n  b", indented.text)
        assertEquals(2, indented.selectionStart)
        assertEquals("a\nb", outdented.text)
        assertEquals(0, outdented.selectionStart)
        assertEquals(3, outdented.selectionEnd)
    }

    @Test fun renderedTextMarksEmbedRuleAndListStyles() {
        val rendered = JournalParser.render("- item\n---\n![voice](voice/clip.m4a)")

        assertTrue(rendered.text.startsWith("• item"))
        assertTrue(rendered.text.contains('\u200B'))
        assertTrue(rendered.styles.any { it.style == JournalStyle.BULLET })
        assertTrue(rendered.styles.any { it.style == JournalStyle.RULE })
        assertEquals("voice/clip.m4a", rendered.embeds.single().embed.path)
        assertEquals(rendered.text.length + 1, rendered.transformedToOriginal.size)
    }
}
