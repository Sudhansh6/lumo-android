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
class GleanWorkPageTest {
    private val a = UUID.randomUUID().toString().replace("-", "")
    private val b = UUID.randomUUID().toString().replace("-", "")
    private val block = UUID.randomUUID().toString().replace("-", "")
    private val search = "/v1/search"
    private val page = "/v1/pages/$a"
    private val body = "/v1/blocks/$a/children?page_size=100"
    private fun rich(text: String) = JsonArray(listOf(buildJsonObject { put("plain_text", text) }))
    private fun page(id: String, title: String = GleanWorkPage.TITLE) = buildJsonObject {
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
    private class Wire(val replies: ArrayDeque<Pair<String, NotionResponse>>) : NotionTransport {
        val methods = mutableListOf<String>()
        override fun send(method: String, path: String, body: String?): NotionResponse {
            val (expected, response) = replies.removeFirst()
            assertEquals(expected, path)
            if (path == "/v1/search") {
                assertEquals("POST", method)
                val query = NotionClient.parse(body!!)!!
                assertEquals(GleanWorkPage.TITLE, query.str("query")); assertEquals("page", query.obj("filter")?.str("value"))
            } else { assertEquals("GET", method); assertNull(body) }
            methods += method
            return response
        }
    }
    private fun run(vararg calls: Pair<String, JsonObject>, previous: WorkPage? = null, selected: String? = null): WorkState {
        val wire = Wire(ArrayDeque(calls.map { it.first to NotionResponse(200, it.second.toString()) }))
        val result = GleanWorkPull(NotionClient(wire, NotionRateLimiter(0), maxAttempts = 1)).load(previous, selected)
        assertTrue("must finish exactly these read requests", wire.replies.isEmpty())
        return result
    }

    @Test fun exactTitleAcrossCaseWhitespaceAndHyphensOnly() {
        assertTrue(GleanWorkPage.matches("  GLEAN  day — to‑day  "))
        listOf("Glean day-to-day 2026", "Team Glean day-to-day", "Gleandaytoday", "Glean day/to/day", "Glean day-to-day-").forEach {
            assertFalse(it, GleanWorkPage.matches(it))
        }
    }
    @Test fun noExactMatchNeverReadsABody() {
        assertSame(WorkState.NotFound, run(search to list(page(b, "Glean day-to-day archive"))))
    }
    @Test fun duplicateOnLaterPageNeverReadsABodyOrPicksFirst() {
        val state = run(search to list(page(a), next = "second"), search to list(page(b, "GLEAN DAY-TO-DAY"))) as WorkState.Ambiguous
        assertEquals(setOf(a, b), state.ids.toSet())
    }
    @Test fun chosenIdMustStillBeAnExactAuthorizedMatch() {
        assertSame(WorkState.Mismatch, run(search to list(page(a)), selected = b))
        val saved = run(search to list(page(a), page(b)), page to page(a), body to list(), page to page(a), selected = a) as WorkState.Saved
        assertEquals(a, saved.page.id); assertTrue(saved.page.body.isEmpty())
    }
    @Test fun repeatedObjectIsOnePageAndNoLinkedOrSyncedBlockIsFollowed() {
        val s = run(search to list(page(a), next = "more"), search to list(page(a), page(b, "Glean")), page to page(a),
            body to list(node("child_page", child = true), node("synced_block", child = true), node("image"), node("paragraph")), page to page(a)) as WorkState.Saved
        assertEquals(a, s.page.id); assertEquals("[Test] note", s.page.body)
    }
    @Test fun pinnedRefreshNeverSearchesAndRefusesRenamedWrongOrArchivedId() {
        val old = WorkPage(a, "[Test] cached")
        for (bad in listOf(page(a, "Glean day-to-day old"), page(b), JsonObject(page(a) + ("archived" to kotlinx.serialization.json.JsonPrimitive(true))))) {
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
            return GleanWorkPull(NotionClient(transport, NotionRateLimiter(0), maxAttempts = 1)).load(cached)
        }
        val cached = read(0, previous) as WorkState.Saved
        assertTrue(cached.offline); assertSame(previous, cached.page)
        assertSame(WorkState.Failed, read(0, null))
        assertSame(WorkState.Failed, read(500, previous))
        assertSame(WorkState.AccessLost, read(401, previous)); assertSame(WorkState.AccessLost, read(403, previous))
        assertSame(WorkState.Mismatch, read(404, previous))
    }
    @Test fun markdownRequiresApprovedNameAndHeadingAndKeepsAStableIdentity() {
        val name = "Glean day-to-day $a.md"
        val text = "\uFEFF# Glean day–to–day\r\n\r\n[Test] imported"
        val s = GleanWorkPage.importFile(name, "picked", null) { text.byteInputStream() } as WorkState.Saved
        assertEquals("file:$a", s.page.id); assertEquals("[Test] imported", s.page.body)
        assertSame(WorkState.Mismatch, GleanWorkPage.importFile("Glean day-to-day archive.md", "picked", null) { error("should not open") })
        assertSame(WorkState.Mismatch, GleanWorkPage.importFile(name, "picked", "file:$b") { error("should not open") })
        assertSame(WorkState.Mismatch, GleanWorkPage.importFile(name, "picked", null) { "# Glean day-to-day archive".byteInputStream() })
        assertSame(WorkState.Mismatch, GleanWorkPage.importFile("workspace.zip", "picked", null) { error("should not open") })
        val plain = GleanWorkPage.importFile("Glean day-to-day.md", "document-id", null) { text.byteInputStream() } as WorkState.Saved
        assertEquals("file:document-id", plain.page.id)
    }
}
