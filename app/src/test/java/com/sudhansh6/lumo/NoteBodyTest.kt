package com.sudhansh6.lumo

import java.time.LocalDate
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteBodyTest {
    private val sample = listOf(
        "Morning notes with a [link](https://example.com) and \$e = mc^2\$.",
        "![voice](voice/20261119-090000-000.m4a)",
        "![Sunset](media/import/ab12/sunset.jpg)",
        "[Trip plan.pdf](media/import/ab12/Trip plan.pdf)",
        "[Reading list](lumo-page:p-0123456789abcdef0123456789abcdef)",
        "[Old style](lumo://page/p-abc)",
        "| Book | Status |",
        "| --- | :---: |",
        "| Dune | done \\| loved |",
        "| Hyperion | reading |",
        "<details>",
        "<summary>Gratitude</summary>",
        "- family",
        "<details><summary>Nested</summary>",
        "inner",
        "</details>",
        "</details>",
        "```kotlin",
        "val x = 1",
        "```",
        "> \uD83D\uDCA1 Remember to stretch",
        "> a quote",
        "---",
        "## Evening",
        "- [ ] call mom",
        "    - nested bullet",
        "1. first",
        "",
    ).joinToString("\n") + "\n"

    @Test fun detectsEveryStructuralBlock() {
        val blocks = NoteBody.spans(NoteBody.lines(sample)).map { it.block }
        assertEquals(NoteBlock.Media(JournalEmbed(NoteKind.VOICE, "voice/20261119-090000-000.m4a")), blocks[0])
        assertEquals(NoteBlock.Image("Sunset", "media/import/ab12/sunset.jpg"), blocks[1])
        assertEquals(NoteBlock.FileLink("Trip plan.pdf", "media/import/ab12/Trip plan.pdf"), blocks[2])
        assertEquals(NoteBlock.PageLink("Reading list", "p-0123456789abcdef0123456789abcdef"), blocks[3])
        assertEquals(NoteBlock.PageLink("Old style", "p-abc"), blocks[4])
        assertEquals(NoteBlock.Table(listOf(listOf("Book", "Status"), listOf("Dune", "done | loved"), listOf("Hyperion", "reading"))), blocks[5])
        val toggle = blocks[6] as NoteBlock.Toggle
        assertEquals("Gratitude", toggle.summary)
        assertEquals(listOf("- family", "<details><summary>Nested</summary>", "inner", "</details>"), toggle.lines)
        assertEquals(NoteBlock.Toggle("Nested", listOf("inner")), NoteBody.spans(toggle.lines).single().block)
        assertEquals(NoteBlock.Code("kotlin", "val x = 1"), blocks[7])
        assertEquals(8, blocks.size)
    }

    @Test fun unclosedOrMalformedStructureStaysText() {
        listOf("```\nno close", "<details>\n<summary>x</summary>\nno close", "| a | b |\nno separator", "![x](voice/a.m4a) trailing",
            "[x](https://not-a-file)", "![x](media/a.png) ").forEach { body ->
            assertTrue(body, NoteBody.spans(NoteBody.lines(body)).isEmpty())
        }
    }

    @Test fun styledInlineAndLineBlocks() {
        fun styles(line: String) = JournalParser.render(line).styles
        val link = styles("see [Lumo](https://lumo.app) now").single { it.style == JournalStyle.LINK }
        assertEquals("https://lumo.app", link.url)
        assertEquals("Lumo", JournalParser.render("see [Lumo](https://lumo.app) now").text.substring(link.start, link.end))
        assertEquals("lumo-page:p-abc", styles("go [there](lumo-page:p-abc)").single { it.style == JournalStyle.LINK }.url)
        assertTrue(styles("energy \$E=mc^2\$ ok").any { it.style == JournalStyle.EQUATION })
        assertFalse(styles("costs \$5 and \$10").any { it.style == JournalStyle.EQUATION })
        assertTrue(styles("> \uD83D\uDCA1 idea").any { it.style == JournalStyle.CALLOUT })
        assertTrue(styles("> [!callout] idea").any { it.style == JournalStyle.CALLOUT })
        assertTrue(styles("> words").any { it.style == JournalStyle.QUOTE })
        (1..3).forEach { level -> assertEquals(level, styles("${"#".repeat(level)} Title").single { it.style == JournalStyle.HEADING }.depth) }
        assertTrue(styles("---").any { it.style == JournalStyle.RULE })
        assertTrue(styles("- [x] done").any { it.style == JournalStyle.CHECKBOX })
        assertTrue(styles("3. third").any { it.style == JournalStyle.NUMBER })
    }

    @Test fun listNestingFollowsTheRunsIndentUnit() {
        val notion = JournalParser.render("- a\n    - b\n        - c").styles.filter { it.style == JournalStyle.LIST }.map { it.depth }
        assertEquals(listOf(0, 1, 2), notion)
        val lumo = JournalParser.render("- a\n  - b\n    - c").styles.filter { it.style == JournalStyle.LIST }.map { it.depth }
        assertEquals(listOf(0, 1, 2), lumo)
    }

    @Test fun blankLinesBecomeSpacersWithoutBreakingOffsets() {
        val rendered = JournalParser.render("one\n\ntwo\n")
        assertEquals(2, rendered.styles.count { it.style == JournalStyle.BLANK })
        assertMappingConsistent("one\n\ntwo\n")
    }

    @Test fun partsRoundTripToTheExactBody() {
        val lines = NoteBody.lines(sample)
        val rebuilt = NoteBody.parts(sample).flatMap { part ->
            when (part) {
                is BodyPart.Text -> if (part.lineCount == 0) emptyList() else part.text.split('\n')
                is BodyPart.Block -> lines.subList(part.span.start, part.span.end)
            }
        }
        assertEquals(lines, rebuilt)
        // Editing nothing changes nothing, for every run.
        NoteBody.parts(sample).filterIsInstance<BodyPart.Text>().forEach { run ->
            assertEquals(sample, NoteBody.replaceRun(sample, run.afterKey, run.text))
        }
    }

    @Test fun editingARunKeepsEveryBlockByteForByte() {
        val runs = NoteBody.parts(sample).filterIsInstance<BodyPart.Text>()
        val edited = NoteBody.replaceRun(sample, runs.last().afterKey, "rewritten\n| fake | row |\n```\n<details>\n![x](media/y.png)")
        assertEquals(NoteBody.structure(sample), NoteBody.structure(edited))
        assertTrue(edited.contains("| fake | row | \n")) // typed structure is neutralized, text kept
    }

    @Test fun randomRunEditsNeverChangeStructure() {
        val random = Random(7)
        val pieces = listOf("text", "| a |", "| --- |", "```", "<details>", "</details>", "<summary>s</summary>", "![i](media/p.png)",
            "[f](media/f.pdf)", "[p](lumo-page:p-abc)", "![voice](voice/v.m4a)", "@2026-11-19", "- [ ] todo", "> quote", "", "---")
        repeat(400) {
            var body = sample
            val before = NoteBody.structure(body)
            repeat(20) {
                val runs = NoteBody.parts(body).filterIsInstance<BodyPart.Text>()
                val run = runs[random.nextInt(runs.size)]
                val text = List(random.nextInt(0, 6)) { pieces[random.nextInt(pieces.size)] }.joinToString("\n")
                body = NoteBody.replaceRun(body, run.afterKey, text)
                assertEquals(before, NoteBody.structure(body))
            }
        }
    }

    @Test fun journalEditsKeepImportedBlocks() {
        val date = LocalDate.parse("2026-11-19")
        val journal = Journal.parse("@2026-11-19\n$sample")
        val run = journal.parts(date).filterIsInstance<JournalPart.Text>().last()
        val edited = journal.replaceTextRun(date, run.afterEmbedPath, run.text + "\nmore")
        assertEquals(journal.structure(), edited.structure())
        assertTrue(journal.parts(date).any { it is JournalPart.Block && it.span.block is NoteBlock.Table })
        assertTrue(journal.parts(date).any { it is JournalPart.Media })
    }

    @Test fun pageIdsFromBothLinkForms() {
        assertEquals("p-abc", NoteBody.pageId("lumo-page:p-abc"))
        assertEquals("p-abc", NoteBody.pageId("lumo://page/p-abc"))
        assertNull(NoteBody.pageId("https://example.com"))
        assertNotNull(NoteBody.pageId("lumo-page:p-0123456789abcdef0123456789abcdef"))
    }

    @Test fun offsetMappingStaysConsistentOnRandomText() {
        val random = Random(11)
        val alphabet = listOf("a", " ", "\n", "[", "]", "(", ")", "$", "*", "#", ">", "-", "|", "1.", "\uD83D\uDCA1", "https://x", "\t")
        repeat(2_000) { assertMappingConsistent(List(random.nextInt(0, 30)) { alphabet[random.nextInt(alphabet.size)] }.joinToString("")) }
    }

    private fun assertMappingConsistent(text: String) {
        val r = JournalParser.render(text)
        assertEquals(text.length + 1, r.originalToTransformed.size)
        assertEquals(r.text.length + 1, r.transformedToOriginal.size)
        r.originalToTransformed.forEach { assertTrue(text, it in 0..r.text.length) }
        r.transformedToOriginal.forEach { assertTrue(text, it in 0..text.length) }
        r.originalToTransformed.toList().zipWithNext().forEach { (a, b) -> assertTrue(text, a <= b) }
        r.styles.forEach { assertTrue(text, it.start in 0..r.text.length && it.end in it.start..r.text.length) }
    }
}
