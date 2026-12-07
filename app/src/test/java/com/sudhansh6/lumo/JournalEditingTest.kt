package com.sudhansh6.lumo

import java.time.LocalDate
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JournalEditingTest {
    private fun edit(text: String, caret: Int = text.length) = JournalEdit(text, caret)

    @Test fun slashQueryOpensAtWordStartAndClosesOnSpaceOrSelection() {
        assertEquals("", JournalParser.slashQuery(edit("/")))
        assertEquals("he", JournalParser.slashQuery(edit("note /he")))
        assertEquals("", JournalParser.slashQuery(edit("line\n/")))
        assertNull(JournalParser.slashQuery(edit("a/b")))
        assertNull(JournalParser.slashQuery(edit("/he ")))
        assertNull(JournalParser.slashQuery(edit("no slash")))
        assertNull(JournalParser.slashQuery(JournalEdit("/he", 0, 3)))
        assertEquals("", JournalParser.slashQuery(JournalEdit("/", 99)))
    }

    @Test fun backspaceOverTheSlashClosesTheMenu() {
        assertNull(JournalParser.slashQuery(edit("note ")))
    }

    @Test fun withoutSlashTokenRemovesOnlyTheToken() {
        assertEquals(JournalEdit("note ", 5), JournalParser.withoutSlashToken(edit("note /hea")))
        assertEquals(JournalEdit("ab  cd", 3), JournalParser.withoutSlashToken(edit("ab /x cd", 5)))
        assertEquals(JournalEdit("", 0), JournalParser.withoutSlashToken(edit("/")))
        assertEquals(edit("plain"), JournalParser.withoutSlashToken(edit("plain")))
    }

    @Test fun linePrefixSetsReplacesAndToggles() {
        assertEquals(JournalEdit("[] item", 7), JournalParser.withLinePrefix(edit("item"), "[] ", toggle = true))
        assertEquals(JournalEdit("item", 4), JournalParser.withLinePrefix(edit("- item"), "- ", toggle = true))
        assertEquals("a", JournalParser.withLinePrefix(edit("* a"), "- ", toggle = true).text)
        assertEquals("done", JournalParser.withLinePrefix(edit("[x] done"), "[] ", toggle = true).text)
        assertEquals("  1. x", JournalParser.withLinePrefix(edit("  - x"), "1. ", toggle = false).text)
        assertEquals("Title", JournalParser.withLinePrefix(edit("# Title"), "", toggle = false).text)
        assertEquals("first\n# second\nthird", JournalParser.withLinePrefix(edit("first\nsecond\nthird", 8), "# ", toggle = false).text)
        assertEquals(JournalEdit("- ", 2), JournalParser.withLinePrefix(edit(""), "- ", toggle = false))
        assertEquals("a\n- ", JournalParser.withLinePrefix(edit("a\n"), "- ", toggle = false).text)
    }

    @Test fun dividerGoesOnItsOwnLine() {
        assertEquals(JournalEdit("---\n", 4), JournalParser.insertLine(edit(""), "---"))
        assertEquals(JournalEdit("text\n---\n", 9), JournalParser.insertLine(edit("text"), "---"))
    }

    @Test fun checkboxTapTogglesOnlyOnTheBox() {
        assertEquals("[x] buy milk", JournalParser.toggledCheckbox("[] buy milk", 1))
        assertEquals("a\n  [] b", JournalParser.toggledCheckbox("a\n  [x] b", 4))
        assertNull(JournalParser.toggledCheckbox("[] buy milk", 6))
        assertNull(JournalParser.toggledCheckbox("plain", 0))
    }

    @Test fun helpersNeverThrowAndKeepTheCaretInBounds() {
        val random = Random(7)
        val alphabet = listOf("a", " ", "\n", "/", "- ", "[] ", "[x] ", "# ", "1. ", "\t", "@", "*")
        repeat(5_000) {
            val text = buildString { repeat(random.nextInt(0, 12)) { append(alphabet.random(random)) } }
            val caret = random.nextInt(-2, text.length + 3)
            val start = JournalEdit(text, caret)
            listOf(
                JournalParser.withoutSlashToken(start),
                JournalParser.withLinePrefix(start, listOf("", "- ", "[] ", "# ", "1. ").random(random), random.nextBoolean()),
                JournalParser.insertLine(start, "---"),
                JournalParser.insertText(start, "/")
            ).forEach { result ->
                if (caret in 0..text.length) assertTrue("caret out of bounds for '$text' @$caret", result.selectionStart in 0..result.text.length)
            }
            JournalParser.slashQuery(start)
            JournalParser.toggledCheckbox(text, caret)
        }
    }

    @Test fun typedStructureLookalikesStayPlainText() {
        val date = LocalDate.parse("2026-11-05")
        val journal = Journal.parse("@2026-11-05\n![voice](voice/a.m4a)\n")
        val typed = journal.replaceTextRun(date, "voice/a.m4a", "![voice](voice/fake.m4a)\n@2026-11-06\nok")
        val reparsed = Journal.parse(typed.serialize())

        assertEquals(listOf("voice/a.m4a"), reparsed.embeds().map { it.embed.path })
        assertEquals(listOf(date), reparsed.sections.map { it.date })
        assertTrue(reparsed.serialize().contains("@2026-11-06 \nok"))
    }

    /** Property: no sequence of text-run edits can add, drop or reorder media lines, or change the days. */
    @Test fun editingTextRunsNeverChangesMedia() {
        val random = Random(42)
        val lineTokens = listOf(
            "", "hello", "/", "/he", "- a", "  - b", "[] t", "[x] d", "# H", "1. one", "---", "@2026-11-05",
            "![voice](voice/fake.m4a)", "![video](video/fake.mp4)", "\u200B", " ", "**bold**", "text / more"
        )
        repeat(400) { round ->
            val dates = (0 until random.nextInt(1, 4)).map { LocalDate.parse("2026-11-01").plusDays(it.toLong() * 2) }
            var mediaIndex = 0
            val source = buildString {
                dates.forEach { date ->
                    append('@').append(date).append('\n')
                    repeat(random.nextInt(0, 8)) {
                        if (random.nextInt(3) == 0) {
                            val kind = if (random.nextBoolean()) "voice" else "video"
                            append("![$kind]($kind/clip-$round-${mediaIndex++}.${if (kind == "voice") "m4a" else "mp4"})\n")
                        } else append(lineTokens.random(random)).append('\n')
                    }
                    if (random.nextBoolean()) append('\n')
                }
            }
            var journal = Journal.parse(source).ensureToday(dates.last())
            val media = journal.embeds().map { it.embed }
            val days = journal.sections.map { it.date }
            repeat(25) {
                val date = days.random(random)
                val run = journal.parts(date).filterIsInstance<JournalPart.Text>().random(random)
                val text = (0 until random.nextInt(0, 5)).joinToString("\n") { lineTokens.random(random) }
                journal = journal.replaceTextRun(date, run.afterEmbedPath, text)

                val edited = journal.parts(date).filterIsInstance<JournalPart.Text>().first { it.afterEmbedPath == run.afterEmbedPath }
                val expected = JournalParser.splitLines(text).joinToString("\n", transform = JournalParser::asPlainLine)
                assertEquals(expected.trimEnd('\n'), edited.text.trimEnd('\n'))
                assertEquals(media, journal.embeds().map { it.embed })
                val reparsed = Journal.parse(journal.serialize())
                assertEquals(media, reparsed.embeds().map { it.embed })
                assertEquals(days, reparsed.sections.map { it.date })
            }
        }
    }
}
