package com.sudhansh6.lumo

import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AuthoredConnectorTest {
    @get:Rule val files = TemporaryFolder()
    private val url = "https://fixture.example.test/list"
    private val id = WebSourceIds.forUrl(url)
    private val source = WebSource(id, url, "Fixture")
    private val reader = AuthoredConnector(ConnectorFields(".record", "h2", "a", ".detail"),
        ConnectorFields("article", ".label", "a", ".description"))
    private val policy: (String) -> ActionDisposition = { ActionDisposition.AUTO }
    private val row = WebRow("[Test] Record 42", "[Test] A record detail", "", 0, "/records/42")
    private fun page(primary: List<WebRow>, alternate: List<WebRow> = emptyList(), location: String = url) =
        WebPageResult(true, false, "Fixtures", location, "", 1, rows = primary, alternateRows = alternate)

    @Test fun approvalStoresOnlyAValidatedMappingForAnExistingSource() = runBlocking {
        val store = UiConfigStore(files.root)
        val before = store.load()
        val author = AuthoredConnectorPreview { name -> source.takeIf { name == "Fixture" } }
        val args = buildJsonObject {
            put("source", "Fixture")
            put("primary", buildJsonObject { put("row", ".record"); put("title", "h2"); put("link", "a") })
        }
        val wire = AskPreviewTurn(listOf(author))
        wire.accept(AiDelta.ToolCall("reader-fixture", author.tool.name, args))
        assertNull(wire.reply(before.config)?.change)
        wire.accept(AiDelta.Done("fixture-model", AiUsage(), JsonArray(emptyList())))
        val reply = requireNotNull(wire.reply(before.config))
        val edit = requireNotNull(AskInterface.preview(reply, before).second)
        assertEquals(before, store.load())
        assertEquals(AskEditState.PROPOSED, AskInterface.commit(edit, store, locked = { true }, policy = policy).state)
        val applied = AskInterface.commit(edit, store, locked = { false }, policy = policy)
        assertEquals(AskEditState.APPLIED, applied.state)
        val durable = UiConfigStore(files.root)
        assertEquals(setOf(id), durable.load().config.authoredConnectors.keys)
        assertEquals(AskEditState.UNDONE, AskInterface.undo(applied, durable, locked = { false }, policy = policy).state)
        assertTrue(durable.load().config.authoredConnectors.isEmpty())
        assertNull(author.reply(buildJsonObject { put("source", "Unapproved"); put("primary", args.getValue("primary")) }, before.config).change)
    }

    @Test fun repairedReaderPreservesExactRecordIdentityAcrossMarkupChanges() {
        val july = 1_800_000_000_000L
        fun verify(page: WebPageResult) = AuthoredConnectors.verify(id, url, reader, page, july, ZoneOffset.UTC, true)
        val first = requireNotNull(verify(page(listOf(row))))
        assertFalse(first.usedFallback)
        val fallback = requireNotNull(verify(page(emptyList(), listOf(row.copy(href = "https://fixture.example.test/records/42")))))
        assertTrue(fallback.usedFallback)
        assertEquals(WebSourceIndex.id(first.records.single()), WebSourceIndex.id(fallback.records.single()))
        assertEquals("https://fixture.example.test/records/42", WebSourceIndex.hit(fallback.records.single()).path)
        assertNull(verify(page(emptyList())))
        assertNull(AuthoredConnectors.verify(id, url, reader.copy(fallback = null), page(emptyList(), listOf(row)), july, ZoneOffset.UTC, true))
    }

    @Test fun rejectsCrossOriginAndAmbiguousRecordLinks() {
        fun verify(page: WebPageResult) = AuthoredConnectors.verify(id, url, reader, page, 1_800_000_000_000L, ZoneOffset.UTC, true)
        assertNull(verify(page(listOf(row.copy(href = "https://unrelated.example.test/records/42")))))
        assertNull(verify(page(listOf(row, row.copy(title = "[Test] Different title")))))
        assertNull(verify(page(listOf(row), location = "https://sub.fixture.example.test/list")))
        assertNull(verify(page(listOf(row.copy(href = "/list#label")))))
        assertNull(AuthoredConnectors.decode("""{"primary":{"row":"main:has(div)","title":"h2","link":"a"}}"""))
        assertFalse(AuthoredConnectors.eligible(url, WebSiteProfile("fixture.example.test", kind = "messages")))
    }
}
