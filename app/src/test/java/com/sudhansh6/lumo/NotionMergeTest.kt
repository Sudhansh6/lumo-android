package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Per-block three-way merge and push: one side wins, both kept on a real conflict, offline edits retried without duplicates. */
class NotionMergeTest {
    private fun item(id: String, md: String, readOnly: Boolean = false) = NotionItem(id, if (readOnly) "bookmark" else "paragraph", md, readOnly)
    private fun base(vararg pairs: Pair<String, String>) = pairs.map { (id, md) -> NotionBase(id, NotionMerge.hash(md), "paragraph") }
    private fun lumo(vararg mds: String) = mds.map { LumoSegment(it) }
    private val synced = base("a" to "[Test] one", "b" to "[Test] two", "c" to "[Test] three")
    private val notionSame = listOf(item("a", "[Test] one"), item("b", "[Test] two"), item("c", "[Test] three"))

    @Test fun nothingChangedNothingMoves() {
        val r = NotionMerge.merge(synced, notionSame, lumo("[Test] one", "[Test] two", "[Test] three"))
        assertTrue(r.items.all { it.state == OutState.SYNCED })
        assertEquals(0, r.pending)
    }

    @Test fun aPhoneEditIsPushedToItsBlock() {
        val r = NotionMerge.merge(synced, notionSame, lumo("[Test] one", "[Test] two, edited on the phone", "[Test] three"))
        val update = r.items.single { it.state == OutState.UPDATE }
        assertEquals("b" to "[Test] two, edited on the phone", update.id to update.md)
        assertEquals("[Test] two", update.oldMd)
        assertEquals(0, r.conflicts)
    }

    @Test fun aLaptopEditComesToThePhone() {
        val notion = listOf(item("a", "[Test] one"), item("b", "[Test] two, typed on the laptop"), item("c", "[Test] three"))
        val r = NotionMerge.merge(synced, notion, lumo("[Test] one", "[Test] two", "[Test] three"))
        assertEquals(listOf("[Test] one", "[Test] two, typed on the laptop", "[Test] three"), r.mds)
        assertEquals(0, r.pending)
    }

    @Test fun bothSidesChangedTheSameBlockKeepsBoth() {
        val notion = listOf(item("a", "[Test] one"), item("b", "[Test] two (laptop)"), item("c", "[Test] three"))
        val r = NotionMerge.merge(synced, notion, lumo("[Test] one", "[Test] two (phone)", "[Test] three"))
        assertEquals(1, r.conflicts)
        assertEquals(listOf("[Test] one", "[Test] two (laptop)", NotionMerge.conflictNote(), "[Test] two (phone)", "[Test] three"), r.mds)
        // Notion's stays in place; the note and the phone's copy go to Notion as new siblings.
        assertEquals(listOf(OutState.SYNCED, OutState.SYNCED, OutState.INSERT, OutState.INSERT, OutState.SYNCED), r.items.map { it.state })
        assertTrue(r.items.filter { it.state == OutState.INSERT }.all { it.conflict })
    }

    @Test fun theSameEditOnBothSidesIsNoConflict() {
        val notion = listOf(item("a", "[Test] one"), item("b", "[Test] **two** fixed"), item("c", "[Test] three"))
        val r = NotionMerge.merge(synced, notion, lumo("[Test] one", "[Test] two fixed", "[Test] three"))
        assertEquals(0, r.conflicts)
        assertEquals(0, r.pending)
    }

    @Test fun aPhoneDeleteIsPushedUnlessTheLaptopEditedIt() {
        val gone = NotionMerge.merge(synced, notionSame, lumo("[Test] one", "[Test] three"))
        assertEquals(listOf("b"), gone.deletes.map { it.id })
        val edited = listOf(item("a", "[Test] one"), item("b", "[Test] two, laptop edit"), item("c", "[Test] three"))
        val kept = NotionMerge.merge(synced, edited, lumo("[Test] one", "[Test] three"))
        assertTrue(kept.deletes.isEmpty())
        assertEquals(listOf("[Test] one", "[Test] two, laptop edit", "[Test] three"), kept.mds)
    }

    @Test fun aLaptopDeleteRemovesItUnlessThePhoneEditedIt() {
        val notion = listOf(item("a", "[Test] one"), item("c", "[Test] three"))
        assertEquals(listOf("[Test] one", "[Test] three"), NotionMerge.merge(synced, notion, lumo("[Test] one", "[Test] two", "[Test] three")).mds)
        val r = NotionMerge.merge(synced, notion, lumo("[Test] one", "[Test] two, phone edit", "[Test] three"))
        assertEquals(listOf("[Test] one", "[Test] two, phone edit", "[Test] three"), r.mds)
        assertEquals(OutState.INSERT, r.items[1].state)
    }

    @Test fun newBlocksLandWhereTheyWereWritten() {
        val notion = listOf(item("a", "[Test] one"), item("n", "[Test] laptop line"), item("b", "[Test] two"), item("c", "[Test] three"))
        val r = NotionMerge.merge(synced, notion, lumo("[Test] top", "[Test] one", "[Test] two", "[Test] phone line", "[Test] three"))
        assertEquals(listOf("[Test] top", "[Test] one", "[Test] laptop line", "[Test] two", "[Test] phone line", "[Test] three"), r.mds)
        assertEquals(listOf(OutState.INSERT, OutState.SYNCED, OutState.SYNCED, OutState.SYNCED, OutState.INSERT, OutState.SYNCED), r.items.map { it.state })
    }

    @Test fun readOnlyBlocksAreNeverDeletedAndAPhoneEditIsKeptBeside() {
        val b = listOf(NotionBase("x", NotionMerge.hash("[⧉ Notion bookmark](https://example.com)"), "bookmark", readOnly = true))
        val notion = listOf(item("x", "[⧉ Notion bookmark](https://example.com)", readOnly = true))
        val deleted = NotionMerge.merge(b, notion, emptyList())
        assertTrue(deleted.deletes.isEmpty())
        assertEquals(notion.map { it.md }, deleted.mds)
        val edited = NotionMerge.merge(b, notion, lumo("[Test] I typed over it"))
        assertEquals(1, edited.conflicts)
        assertEquals("[Test] I typed over it", edited.mds.last())
    }

    @Test fun phoneOnlyMediaStaysInPlaceAndIsNeverPushed() {
        val r = NotionMerge.merge(synced, notionSame, listOf(LumoSegment("[Test] one"), LumoSegment("![voice](voice/test.m4a)", localOnly = true), LumoSegment("[Test] two"), LumoSegment("[Test] three")))
        assertEquals(OutState.LOCAL, r.items[1].state)
        assertEquals("![voice](voice/test.m4a)", r.mds[1])
        assertEquals(0, r.pending)
    }

    @Test fun firstSyncMatchesWhatTheImportAlreadyHas() {
        // The old import spelled things differently; matched text is adopted from Notion, not duplicated.
        val notion = listOf(item("a", "[Test] **Morning** run"), item("b", "[Test] uncached block"), item("c", "[Test] lunch"))
        val r = NotionMerge.merge(emptyList(), notion, lumo("[Test] Morning run", "[Test] lunch", "[Test] written on the phone"))
        assertEquals(listOf("[Test] **Morning** run", "[Test] uncached block", "[Test] lunch", "[Test] written on the phone"), r.mds)
        assertEquals(listOf("[Test] written on the phone"), r.items.filter { it.state == OutState.INSERT }.map { it.md })
        assertTrue(r.deletes.isEmpty())
    }

    // --- Push ---

    private val ctx = NotionContext()

    private fun pull(fake: NotionFakes.Fake, parent: String) = NotionBlocks.render(fake.tree(parent), ctx)

    @Test fun pushedInsertsKeepTheirOrderIncludingTheTop() {
        val fake = NotionFakes.Fake()
        val nodes = listOf(NotionFakes.para("[Test] one"), NotionFakes.para("[Test] two"))
        fake.seed("page", nodes)
        val base = nodes.map { NotionBase(it.id, NotionMerge.hash(NotionBlocks.render(listOf(it), ctx).single().md), "paragraph") }
        val r = NotionMerge.merge(base, pull(fake, "page"), lumo("[Test] zero", "[Test] one", "[Test] one and a half", "[Test] two"))
        val outcome = NotionPush(fake, ctx).apply("page", r)
        assertNull(outcome.error)
        assertEquals(listOf("[Test] zero", "[Test] one", "[Test] one and a half", "[Test] two"), pull(fake, "page").map { it.md })
        assertEquals(pull(fake, "page").map { it.id }, outcome.base.map { it.id })
    }

    @Test fun offlineEditsRetryWithoutDuplicates() {
        val fake = NotionFakes.Fake()
        val nodes = listOf(NotionFakes.para("[Test] one"), NotionFakes.para("[Test] two"), NotionFakes.para("[Test] three"))
        fake.seed("page", nodes)
        var base = nodes.map { NotionBase(it.id, NotionMerge.hash(NotionBlocks.render(listOf(it), ctx).single().md), "paragraph") }
        val phone = lumo("[Test] one, edited", "[Test] new A", "[Test] two", "[Test] new B")
        // Offline after the first write: one change lands, the rest wait.
        fake.failAfter = 1
        val first = NotionPush(fake, ctx).apply("page", NotionMerge.merge(base, pull(fake, "page"), phone))
        assertTrue(first.error != null && first.pending > 0)
        base = first.base
        // Back online: the same phone text converges with no repeated block.
        fake.failAfter = Int.MAX_VALUE
        val again = NotionMerge.merge(base, pull(fake, "page"), phone)
        val second = NotionPush(fake, ctx).apply("page", again)
        assertNull(second.error)
        assertEquals(phone.map { it.md }, pull(fake, "page").map { it.md })
        // A third sync has nothing left to do.
        assertEquals(0, NotionMerge.merge(second.base, pull(fake, "page"), phone).pending)
    }

    @Test fun aTypeChangeReplacesTheBlockInPlace() {
        val fake = NotionFakes.Fake()
        val nodes = listOf(NotionFakes.para("[Test] one"), NotionFakes.para("[Test] two"))
        fake.seed("page", nodes)
        val base = nodes.map { NotionBase(it.id, NotionMerge.hash(NotionBlocks.render(listOf(it), ctx).single().md), "paragraph") }
        val phone = lumo("- [Test] one as a bullet", "[Test] two")
        val outcome = NotionPush(fake, ctx).apply("page", NotionMerge.merge(base, pull(fake, "page"), phone))
        assertNull(outcome.error)
        assertEquals(listOf("bulleted_list_item", "paragraph"), fake.tree("page").map { it.type })
        assertEquals(0, NotionMerge.merge(outcome.base, pull(fake, "page"), phone).pending)
    }

    @Test fun twoWayRoundTripConverges() {
        val fake = NotionFakes.Fake()
        fake.seed("page", listOf(NotionFakes.para("[Test] laptop wrote this"), NotionFakes.node("to_do", listOf(NotionFakes.text("[Test] task")), extra = mapOf("checked" to kotlinx.serialization.json.JsonPrimitive(false)))))
        // First sync onto an empty phone page: everything comes down.
        val down = NotionMerge.merge(emptyList(), pull(fake, "page"), emptyList())
        var base = NotionPush(fake, ctx).apply("page", down).base
        var phone = down.mds
        assertEquals(listOf("[Test] laptop wrote this", "[] [Test] task"), phone)
        // The phone ticks the task and adds a line; the push goes up; the next pull changes nothing.
        phone = listOf("[Test] laptop wrote this", "[x] [Test] task", "[Test] phone added")
        base = NotionPush(fake, ctx).apply("page", NotionMerge.merge(base, pull(fake, "page"), phone.map { LumoSegment(it) })).base
        assertEquals(phone, pull(fake, "page").map { it.md })
        val settled = NotionMerge.merge(base, pull(fake, "page"), phone.map { LumoSegment(it) })
        assertEquals(phone, settled.mds)
        assertEquals(0, settled.pending)
    }
}
