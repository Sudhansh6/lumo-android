package com.sudhansh6.lumo

import java.io.IOException
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

/** All title, body, identity, cursor and transport inputs are synthetic; no network or Android storage. */
class SavedNotionPageTest {
    private val exactTitle = "Studio day-to-day"
    private val a = UUID.randomUUID().toString().replace("-", "")
    private val b = UUID.randomUUID().toString().replace("-", "")
    private val block = UUID.randomUUID().toString().replace("-", "")
    private val search = "/v1/search"
    private val page = "/v1/pages/$a"
    private val body = "/v1/blocks/$a/children?page_size=100"
    private fun rich(text: String) = JsonArray(listOf(buildJsonObject { put("plain_text", text) }))
    private fun page(id: String, title: String = exactTitle) = buildJsonObject {
        put("object", "page"); put("id", id)
        put("properties", buildJsonObject { put("Name", buildJsonObject { put("type", "title"); put("title", rich(title)) }) })
    }
    private fun list(vararg rows: JsonObject, next: String? = null) = buildJsonObject {
        put("results", JsonArray(rows.toList())); put("has_more", next != null); if (next != null) put("next_cursor", next)
    }
    private fun node(type: String, owner: String = a, child: Boolean = false) = buildJsonObject {
        put("object", "block"); put("type", type); put("id", block); put("has_children", child)
        put("parent", buildJsonObject { put("type", "page_id"); put("page_id", owner) })
        put(type, buildJsonObject { put("rich_text", rich("[Test] note")) })
    }
    private inner class Wire(val replies: ArrayDeque<Pair<String, NotionResponse>>) : NotionTransport {
        val methods = mutableListOf<String>()
        override fun send(method: String, path: String, body: String?): NotionResponse {
            val (expected, response) = replies.removeFirst()
            assertEquals(expected, path)
            if (path == "/v1/search") {
                assertEquals("POST", method)
                val query = NotionClient.parse(body!!)!!
                assertEquals(exactTitle, query.str("query")); assertEquals("page", query.obj("filter")?.str("value"))
            } else { assertEquals("GET", method); assertNull(body) }
            methods += method
            return response
        }
    }
    private fun run(vararg calls: Pair<String, JsonObject>, previous: WorkPage? = null, selected: String? = null, title: String? = if (previous == null) exactTitle else null): WorkState {
        val wire = Wire(ArrayDeque(calls.map { it.first to NotionResponse(200, it.second.toString()) }))
        val result = SavedNotionPull(NotionClient(wire, NotionRateLimiter(0), maxAttempts = 1)).load(previous, selected, title)
        assertTrue("must finish exactly these read requests", wire.replies.isEmpty())
        return result
    }

    @Test fun exactTitleAcrossCaseWhitespaceAndHyphensOnly() {
        assertTrue(SavedNotionPage.matches("  STUDIO  day — to‑day  ", exactTitle))
        listOf("Studio day-to-day 2026", "Team Studio day-to-day", "Studiodaytoday", "Studio day/to/day", "Studio day-to-day-").forEach {
            assertFalse(it, SavedNotionPage.matches(it, exactTitle))
        }
    }
    @Test fun noTitleDoesNotListOrReadTheWorkspace() {
        assertSame(WorkState.NeedsTitle, run(title = null))
        assertSame(WorkState.NeedsTitle, run(title = " "))
        assertSame(WorkState.NeedsTitle, run(title = "page\nother"))
    }
    @Test fun legacySnapshotRefreshUsesOnlyItsPinnedIdAndLearnsItsTitle() {
        val state = run(page to page(a), body to list(), page to page(a), previous = WorkPage(a, "old")) as WorkState.Saved
        assertEquals(exactTitle, state.page.title)
        assertEquals(a, state.page.id)
    }
    @Test fun noExactMatchNeverReadsABody() {
        assertSame(WorkState.NotFound, run(search to list(page(b, "Studio day-to-day archive"))))
    }
    @Test fun duplicateOnLaterPageNeverReadsABodyOrPicksFirst() {
        val state = run(search to list(page(a), next = "second"), search to list(page(b, "STUDIO DAY-TO-DAY"))) as WorkState.Ambiguous
        assertEquals(setOf(a, b), state.ids.toSet())
    }
    @Test fun chosenIdMustStillBeAnExactAuthorizedMatch() {
        assertSame(WorkState.Mismatch, run(search to list(page(a)), selected = b))
        val saved = run(search to list(page(a), page(b)), page to page(a), body to list(), page to page(a), selected = a) as WorkState.Saved
        assertEquals(a, saved.page.id); assertEquals(exactTitle, saved.page.title); assertTrue(saved.page.body.isEmpty())
    }
    @Test fun repeatedObjectIsOnePageAndNoLinkedOrSyncedBlockIsFollowed() {
        val s = run(search to list(page(a), next = "more"), search to list(page(a), page(b, "Studio")), page to page(a),
            body to list(node("child_page", child = true), node("synced_block", child = true), node("image"), node("paragraph")), page to page(a)) as WorkState.Saved
        assertEquals(a, s.page.id); assertEquals("[Test] note", s.page.body)
    }
    @Test fun pinnedRefreshNeverSearchesAndRefusesRenamedWrongOrArchivedId() {
        val old = WorkPage(a, "[Test] cached", exactTitle)
        for (bad in listOf(page(a, "Studio day-to-day old"), page(b), JsonObject(page(a) + ("archived" to kotlinx.serialization.json.JsonPrimitive(true))))) {
            assertSame(WorkState.Mismatch, run(page to bad, previous = old))
        }
        assertSame(WorkState.Mismatch, run(page to page(a), body to list(node("paragraph")), page to page(a, "Renamed"), previous = old))
    }
    @Test fun malformedPagingAndForeignParentFailWithoutSavingPartialContent() {
        assertSame(WorkState.Failed, run(search to list(page(a), next = "repeat"), search to list(page(a), next = "repeat")))
        assertSame(WorkState.Mismatch, run(page to page(a), body to list(node("paragraph", owner = b)), previous = WorkPage(a, "")))
    }
    @Test fun onlyOfflineUsesThePreviousSnapshot() {
        val previous = WorkPage(a, "[Test] saved")
        fun read(code: Int, cached: WorkPage?): WorkState {
            val transport = NotionTransport { _, _, _ -> if (code == 0) throw IOException("offline") else NotionResponse(code, "{}") }
            return SavedNotionPull(NotionClient(transport, NotionRateLimiter(0), maxAttempts = 1)).load(cached, requestedTitle = if (cached == null) exactTitle else null)
        }
        val cached = read(0, previous) as WorkState.Saved
        assertTrue(cached.offline); assertSame(previous, cached.page)
        assertSame(WorkState.Failed, read(0, null))
        assertSame(WorkState.Failed, read(500, previous))
        assertSame(WorkState.AccessLost, read(401, previous)); assertSame(WorkState.AccessLost, read(403, previous))
        assertSame(WorkState.Mismatch, read(404, previous))
    }
    @Test fun markdownRequiresApprovedNameAndHeadingAndKeepsAStableIdentity() {
        val name = "Studio day-to-day $a.md"
        val text = "\uFEFF# Studio day–to–day\r\n\r\n[Test] imported"
        val s = SavedNotionPage.importFile(name, "picked", null) { text.byteInputStream() } as WorkState.Saved
        assertEquals("file:$a", s.page.id); assertEquals("[Test] imported", s.page.body)
        assertSame(WorkState.Mismatch, SavedNotionPage.importFile("Studio day-to-day archive.md", "picked", null, exactTitle) { error("should not open") })
        assertSame(WorkState.Mismatch, SavedNotionPage.importFile(name, "picked", "file:$b") { error("should not open") })
        assertSame(WorkState.Mismatch, SavedNotionPage.importFile(name, "picked", null) { "# Studio day-to-day archive".byteInputStream() })
        assertSame(WorkState.Mismatch, SavedNotionPage.importFile("workspace.zip", "picked", null) { error("should not open") })
        val plain = SavedNotionPage.importFile("Studio day-to-day.md", "document-id", null) { text.byteInputStream() } as WorkState.Saved
        assertEquals("file:document-id", plain.page.id)
    }
}
