package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteTextTest {
    @Test fun stripsInlineMarkup() {
        assertEquals("Read Dune and the plan today", NoteText.plain("Read **Dune** and [the plan](lumo-page:p-0123456789abcdef0123456789abcdef) _today_"))
        assertEquals("see docs and code x = 1 and E=mc^2", NoteText.plain("see [docs](https://x.y/a_b) and `code x = 1` and \$E=mc^2\$"))
        assertEquals("costs \$5 and \$10", NoteText.plain("costs \$5 and \$10"))
        assertEquals("snake_case_name stays", NoteText.plain("snake_case_name stays"))
        assertEquals("Page title", NoteText.plain("[[Page title]]"))
    }

    @Test fun stripsBlockMarkupAndToggleTags() {
        val body = """
            ## Evening
            > 💡 Remember to stretch
            > [!callout] Hydrate
            - [ ] call mom
            [] lumo todo
            - bullet
            <details>
            <summary>Gratitude</summary>
            family
            </details>
            ```kotlin
            val x = 1
            ```
            | Book | Status |
            | --- | --- |
            | Dune | done |
            ![voice](voice/a.m4a)
            ![Sunset](media/s.jpg)
        """.trimIndent()
        assertEquals(
            listOf("Evening", "💡 Remember to stretch", "Hydrate", "call mom", "lumo todo", "bullet", "", "Gratitude", "family", "", "val x = 1",
                "Book · Status", "Dune · done", "Sunset").joinToString("\n"),
            NoteText.plain(body)
        )
    }

    @Test fun neverLeavesPageRefsOrMarkers() {
        val plain = NoteText.plain("See (lumo-page:p-abc) and lumo://page/p-def **x** ~~y~~")
        listOf("lumo-page", "lumo://", "**", "~~", "(", ")").forEach { assertFalse(plain, plain.contains(it)) }
    }

    @Test fun emptyListItemsLeaveNoMarker() {
        // QA Q39: a page whose body starts with an empty item previewed as "-".
        assertEquals("Packed the bags.", NoteText.excerpt("- \n\nPacked the bags.\n"))
        assertEquals("Packed the bags.", NoteText.excerpt("-\n* \n+\n- [ ] \nPacked the bags.\n"))
        assertEquals("", NoteText.excerpt("- \n"))
        // Not markers: a divider, a negative number, a dash inside text.
        assertEquals("-5 degrees today", NoteText.excerpt("-5 degrees today\n"))
        assertEquals("Rain - then sun", NoteText.excerpt("---\nRain - then sun\n"))
    }
    @Test fun searchExcerptsStartNearTheTypedWord() {
        val note = "Slept at one and woke at nine. " + "Long morning notes about the week ahead. ".repeat(6) + "Ava would love a watercolor class for her birthday."
        val shown = excerpt(note, query = "birthday")
        assertTrue(shown, shown.startsWith("\u2026") && shown.contains("birthday"))
        assertEquals(excerpt("Short note"), excerpt("Short note", query = "birthday"))
    }
}
