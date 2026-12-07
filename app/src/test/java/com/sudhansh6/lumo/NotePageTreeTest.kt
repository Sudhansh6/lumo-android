package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotePageTreeTest {
    private fun page(id: String, parent: String?, order: Int = 0, title: String = id, space: String = "p-space") =
        NotePage(id, title, parent, order, space, "", 0, "import", NotePageFormat.PRIVACY_LOCAL)

    // Daily Journal → months → days → sections → notes (5 levels below the root).
    private val pages = listOf(
        page("p-space", null, title = "Daily Journal"),
        page("p-nov", "p-space", 1, "November 2026"),
        page("p-oct", "p-space", 0, "October 2026"),
        page("p-d19", "p-nov", 1, "19 Nov"),
        page("p-d18", "p-nov", 0, "18 Nov"),
        page("p-work", "p-d19", 0, "Work"),
        page("p-standup", "p-work", 0, "Standup"),
        page("p-notes", "p-standup", 0, "Raw notes")
    )
    private val tree = NotePageTree(pages, "p-space")

    @Test
    fun childrenSortByOrderThenTitle() {
        assertEquals(listOf("p-oct", "p-nov"), tree.children("p-space").map { it.id })
        assertEquals(listOf("p-d18", "p-d19"), tree.children("p-nov").map { it.id })
        val tied = NotePageTree(listOf(page("p-space", null), page("p-b", "p-space", 0, "beta"), page("p-a", "p-space", 0, "Alpha")), "p-space")
        assertEquals(listOf("p-a", "p-b"), tied.children("p-space").map { it.id })
    }

    @Test
    fun rowsExpandInlineWithDepthAndChildCounts() {
        assertEquals(listOf("p-oct" to 0, "p-nov" to 0), tree.rows(emptySet()).map { it.page.id to it.depth })
        val open = tree.rows(setOf("p-nov", "p-d19"))
        assertEquals(listOf("p-oct", "p-nov", "p-d18", "p-d19", "p-work"), open.map { it.page.id })
        assertEquals(listOf(0, 0, 1, 1, 2), open.map { it.depth })
        assertEquals(2, open.first { it.page.id == "p-nov" }.childCount)
        assertTrue(open.first { it.page.id == "p-nov" }.expanded)
        // An expanded page under a closed parent stays hidden.
        assertEquals(listOf("p-oct", "p-nov"), tree.rows(setOf("p-d19")).map { it.page.id })
    }

    @Test
    fun ancestorsReachFiveLevelsDeep() {
        assertEquals(listOf("p-space", "p-nov", "p-d19", "p-work", "p-standup"), tree.ancestors("p-notes").map { it.id })
        assertTrue(tree.ancestors("p-space").isEmpty())
        assertEquals("p-standup", tree.parent("p-notes"))
    }

    @Test
    fun orphansAndCyclesHangOffTheRoot() {
        val broken = NotePageTree(listOf(
            page("p-space", null),
            page("p-orphan", "p-missing"),
            page("p-a", "p-b"), page("p-b", "p-a"),
            page("p-other", "p-x", space = "p-elsewhere"),
            page("p-self", "p-self")
        ), "p-space")
        assertEquals(setOf("p-orphan", "p-a", "p-b", "p-self"), broken.children("p-space").map { it.id }.toSet() + broken.children("p-a").map { it.id } + broken.children("p-b").map { it.id })
        assertTrue(broken.ancestors("p-a").size <= 2)
        assertEquals("p-space", broken.parent("p-orphan"))
        assertEquals("p-space", broken.parent("p-self"))
    }

    @Test
    fun movesAppendUnderTheNewParentAndNeverIntoTheirOwnSubtree() {
        val moved = tree.move("p-d19", "p-oct", now = 42)!!
        assertEquals("p-oct", moved.parent)
        assertEquals(0, moved.order)
        assertEquals(42, moved.updatedAt)
        assertEquals(2, tree.move("p-work", "p-nov", 1)!!.order) // after p-d18 (0) and p-d19 (1)
        assertNull(tree.move("p-nov", "p-standup", 1)) // own descendant
        assertNull(tree.move("p-nov", "p-nov", 1))
        assertNull(tree.move("p-space", "p-oct", 1)) // the root never moves
        assertNull(tree.move("p-d18", "p-nov", 1)) // already there
        assertFalse(tree.canMove("p-nov", "p-missing"))
    }

    @Test
    fun moveTargetsExcludeTheSubtreeAndIncludeTheRoot() {
        val targets = tree.moveTargets("p-d19").map { it.page.id }
        assertEquals("p-space", targets.first())
        assertTrue("p-oct" in targets && "p-d18" in targets && "p-nov" in targets)
        assertTrue(targets.none { it in setOf("p-d19", "p-work", "p-standup", "p-notes") })
        assertEquals(0, tree.moveTargets("p-d19").first().depth)
    }

    @Test
    fun deleteTakesTheWholeSubtree() {
        assertEquals(setOf("p-d19", "p-work", "p-standup", "p-notes"), tree.subtree("p-d19"))
        assertEquals(setOf("p-d18"), tree.subtree("p-d18"))
    }

    @Test
    fun nextOrderAppends() {
        assertEquals(2, tree.nextOrder("p-nov"))
        assertEquals(0, tree.nextOrder("p-notes"))
    }

    @Test
    fun leadingEmojiBecomesTheIcon() {
        assertEquals("📓" to "Daily Journal", NotePageTree.iconAndTitle("📓 Daily Journal"))
        assertEquals("👩🏽‍💻" to "Work", NotePageTree.iconAndTitle("👩🏽‍💻 Work"))
        assertEquals(null to "Plain", NotePageTree.iconAndTitle("Plain"))
        assertEquals(null to "Untitled", NotePageTree.iconAndTitle("  "))
    }

    @Test
    fun bothLinkFormsResolveToAPageId() {
        assertEquals("p-0a1b", PageLinks.id("lumo://page/p-0a1b"))
        assertEquals("p-0a1b", PageLinks.id("lumo-page:p-0a1b"))
        assertNull(PageLinks.id("https://notion.so/p-0a1b"))
        assertNull(PageLinks.id("lumo-page:../etc"))
        assertTrue(NotePageFormat.validId(PageLinks.newId()))
    }

    @Test fun monthPagesGoByDateNewestFirst() {
        // QA Q15: an import gives unlinked siblings alphabetical positions (April, August, December, ...).
        val titles = listOf("April 2025", "August 2025", "December 2024", "January 2025", "Reading list", "November 2024")
        val pages = listOf(page("p-space", null)) + titles.mapIndexed { i, t -> page("p-$i", "p-space", order = i, title = t) }
        val tree = NotePageTree(pages, "p-space")
        assertEquals(
            listOf("August 2025", "April 2025", "January 2025", "December 2024", "November 2024", "Reading list"),
            tree.children("p-space").map { it.title }
        )
        // A stored order that is already chronological (oldest first here) is the user's or the import's: kept.
        val ascending = listOf(page("p-space", null), page("p-a", "p-space", 0, "Ideas"), page("p-b", "p-space", 1, "March 2025"), page("p-c", "p-space", 2, "May 2025"))
        assertEquals(listOf("Ideas", "March 2025", "May 2025"), NotePageTree(ascending, "p-space").children("p-space").map { it.title })
        // A lone month keeps its stored place.
        val one = listOf(page("p-space", null), page("p-a", "p-space", 0, "Ideas"), page("p-b", "p-space", 1, "May 2025"))
        assertEquals(listOf("Ideas", "May 2025"), NotePageTree(one, "p-space").children("p-space").map { it.title })
    }
}
