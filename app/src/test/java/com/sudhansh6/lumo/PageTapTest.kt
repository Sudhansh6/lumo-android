package com.sudhansh6.lumo

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P0: a tap on a page in the journal opens exactly that page, and nothing else. Invented pages only. */
class PageTapTest {
    private val source = "[Test] see [Alpha](lumo-page:p-alpha) and [Beta](lumo-page:p-beta) or [web](https://example.com) end"
    private val rendered = JournalParser.render(source)

    private fun pageAt(char: Int, editing: Boolean) = JournalLinks.target(rendered.styles, char, editing)?.let(NoteBody::pageId)

    @Test fun everyCharacterOfAChipOpensExactlyThatPageEvenWhileEditing() {
        for (editing in listOf(false, true)) {
            for ((title, id) in listOf("Alpha" to "p-alpha", "Beta" to "p-beta")) {
                val at = rendered.text.indexOf(title)
                assertTrue("$title is shown", at >= 0)
                title.indices.forEach { assertEquals("$title char $it editing=$editing", id, pageAt(at + it, editing)) }
            }
        }
    }

    @Test fun textAroundChipsIsNeverALink() {
        val links = rendered.styles.filter { it.style == JournalStyle.LINK }
        rendered.text.indices.filter { i -> links.none { i >= it.start && i < it.end } }
            .forEach { assertNull("char $it '${rendered.text[it]}'", JournalLinks.target(rendered.styles, it, editing = false)) }
    }

    @Test fun aWebLinkOpensOnlyWhileNotEditing() {
        val at = rendered.text.indexOf("web")
        assertEquals("https://example.com", JournalLinks.target(rendered.styles, at, editing = false))
        assertNull(JournalLinks.target(rendered.styles, at, editing = true))
    }

    @Test fun theRouteGetsExactlyTheTappedPage() {
        listOf("lumo-page:p-alpha", "lumo://page/p-alpha", "page:p-alpha").forEach { uri ->
            assertTrue(uri, NotesRoute.open(uri))
            val request = NotesRoute.requests.value!!
            assertEquals(uri, "p-alpha", request.id)
            NotesRoute.consume(request)
            assertNull(NotesRoute.requests.value)
        }
        assertTrue(!NotesRoute.open("https://example.com"))
        assertNull(NotesRoute.requests.value)
    }

}
