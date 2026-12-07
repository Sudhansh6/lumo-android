package com.sudhansh6.lumo

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOTE-14 / NOTE-17: typing "/" and picking any block, at any caret, in any text, never produces a state
 * the editor can't render. Compose crashes on an offset mapping out of range and on paragraph styles that
 * partly overlap, so both are checked for every intermediate state. Seeded, invented text only.
 */
class SlashStabilityTest {
    private val tokens = listOf(
        "/", "/", "/he", "/to", "/x", " ", "  ", "\n", "\n\n", "- ", "* ", "1. ", "# ", "## ", "[] ", "[x] ", "> ", "! ",
        "---", "**b**", "[Test]", "word", "[a](https://example.com)", "[P](lumo-page:p1)", "@", "@2026-11-19", "😀", "é", "\t", "•", "\$\$x\$\$"
    )

    private fun text(random: Random) = buildString { repeat(random.nextInt(0, 14)) { append(tokens.random(random)) } }

    private fun checkRenders(edit: JournalEdit, context: String) {
        assertTrue("$context selection", edit.selectionStart in 0..edit.text.length && edit.selectionEnd in 0..edit.text.length)
        val rendered = JournalParser.render(edit.text)
        val toT = rendered.originalToTransformed
        val toO = rendered.transformedToOriginal
        assertEquals("$context o→t size", edit.text.length + 1, toT.size)
        assertEquals("$context t→o size", rendered.text.length + 1, toO.size)
        assertTrue("$context o→t range", toT.all { it in 0..rendered.text.length })
        assertTrue("$context t→o range", toO.all { it in 0..edit.text.length })
        assertTrue("$context o→t monotonic", toT.toList().zipWithNext().all { (a, b) -> a <= b })
        assertTrue("$context t→o monotonic", toO.toList().zipWithNext().all { (a, b) -> a <= b })
        rendered.styles.forEach { assertTrue("$context style $it", it.start in 0..it.end && it.end <= rendered.text.length) }
        // The paragraph-level styles annotateJournal adds: Compose requires them nested or disjoint.
        val paragraphs = rendered.styles.filter {
            it.start < it.end && it.style in setOf(JournalStyle.LIST, JournalStyle.QUOTE, JournalStyle.CALLOUT, JournalStyle.BLANK, JournalStyle.HEADING, JournalStyle.RULE)
        }
        for (a in paragraphs) for (b in paragraphs) {
            val disjoint = a.end <= b.start || b.end <= a.start
            val nested = (a.start <= b.start && b.end <= a.end) || (b.start <= a.start && a.end <= b.end)
            assertTrue("$context paragraphs overlap: $a / $b in ${edit.text}", disjoint || nested)
        }
    }

    @Test fun typingSlashAndPickingAnyBlockAlwaysRenders() {
        val random = Random(17)
        repeat(4_000) { round ->
            val base = text(random)
            val caret = random.nextInt(0, base.length + 1)
            // Typing "/" at the caret, as the keyboard or the toolbar's Blocks key does.
            val typed = JournalParser.insertText(JournalEdit(base, caret), "/")
            checkRenders(typed, "round $round typed")
            JournalParser.slashQuery(typed)
            val withQuery = JournalParser.insertText(typed, listOf("", "he", "to", "zz").random(random))
            checkRenders(withQuery, "round $round query")
            JournalParser.slashQuery(withQuery)
            SlashCommand.entries.forEach { command ->
                val stripped = JournalParser.withoutSlashToken(withQuery)
                checkRenders(stripped, "round $round strip")
                val picked = when {
                    command.prefix != null -> JournalParser.withLinePrefix(stripped, command.prefix, toggle = false)
                    command == SlashCommand.DIVIDER -> JournalParser.insertLine(stripped, "---")
                    command == SlashCommand.DATE -> JournalParser.insertText(stripped, "@November 19, 2026 ")
                    command == SlashCommand.PAGE -> JournalParser.insertText(stripped, "[Test page](lumo-page:t1) ")
                    else -> stripped
                }
                checkRenders(picked, "round $round $command")
                // Enter right after picking (list continuation) and indenting both stay renderable too.
                val enter = JournalParser.insertText(picked, "\n")
                checkRenders(JournalParser.continueListOnEnter(picked.text, enter.text, enter.selectionStart) ?: enter, "round $round enter")
                checkRenders(JournalParser.indent(picked.text, picked.selectionStart, picked.selectionEnd, 1), "round $round indent")
            }
        }
    }

    @Test fun slashEditsBesideMediaAreNeverRefusedByTheStore() {
        // NoteStore.saveTextRun refuses (and the editor reverts) any run text that changes media or blocks.
        val random = Random(29)
        val journal = Journal.parse("@2026-11-19\n[Test] before\n![voice](voice/test.m4a)\n[Test] after\n")
        repeat(2_000) { round ->
            val runs = journal.parts(java.time.LocalDate.parse("2026-11-19")).filterIsInstance<JournalPart.Text>()
            val run = runs.random(random)
            val base = run.text + text(random)
            val typed = JournalParser.insertText(JournalEdit(base, random.nextInt(0, base.length + 1)), "/")
            val command = SlashCommand.entries.random(random)
            val stripped = JournalParser.withoutSlashToken(typed)
            val picked = when {
                command.prefix != null -> JournalParser.withLinePrefix(stripped, command.prefix, toggle = false)
                command == SlashCommand.DIVIDER -> JournalParser.insertLine(stripped, "---")
                else -> stripped
            }
            val updated = journal.replaceTextRun(run.date, run.afterEmbedPath, picked.text)
            assertEquals("round $round embeds: ${picked.text}", journal.embeds().map { it.embed }, updated.embeds().map { it.embed })
            assertEquals("round $round structure: ${picked.text}", journal.structure(), updated.structure())
        }
    }

    @Test fun aLoneSlashAndSlashOnlyLinesRender() {
        listOf("/", "//", "/\n/", "- /", "# /", "[] /", "/\n\n/he", "😀/").forEach { checkRenders(JournalEdit(it, it.length), it) }
    }
}
