package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AskWorkImportTest {
    @get:Rule val tmp = TemporaryFolder()

    /** The typed importer keeps its source gate, exact-title pull and commit/read-back; no language router. */
    @Test fun nativeImportReadsOnlyAuthorizedPageAndReportsVerifiedDiskCopyOrHandoff() = runBlocking {
        val file = File(tmp.newFolder(), "fixture.snapshot")
        val id = "a".repeat(32); val other = "b".repeat(32); val canary = "[Test] Synthetic page text 74913"
        val page = """{"object":"page","id":"$id","properties":{"name":{"type":"title","title":[{"plain_text":"Studio schedule"}]}}}"""
        var linked = false; var blocked: WorkState? = null; var reads = 0; var denied = false; var duplicate = false; var corrupt = false
        var bodies = 0
        val wire = NotionTransport { method, path, _ ->
            val json = when (path) {
                "/v1/search" -> { assertEquals("POST", method); """{"results":[$page${if (duplicate) "," + page.replace(id, other) else ""}],"has_more":false}""" }
                "/v1/pages/$id" -> { assertEquals("GET", method); page }
                "/v1/blocks/$id/children?page_size=100" -> { assertEquals("GET", method); bodies++
                    """{"has_more":false,"results":[{"object":"block","type":"paragraph","parent":{"type":"page_id","page_id":"$id"},"paragraph":{"rich_text":[{"plain_text":"$canary"}]}}]}""" }
                else -> error("Unexpected endpoint")
            }
            NotionResponse(if (denied) 403 else 200, json)
        }
        val reader = AskWorkReader {
            importExactWorkPage(7L, blocked, { linked }) {
                reads++
                when (val state = SavedNotionPull(NotionClient(wire, NotionRateLimiter(0), maxAttempts = 1)).load(null, requestedTitle = "Studio schedule")) {
                    is WorkState.Saved -> SavedNotionPage.commit(state.page, { file.writeText(it.id + "\n" + it.title + "\n" + it.body) }, {
                        val saved = file.readLines(); WorkPage(saved.first(), if (corrupt) "stale" else saved.drop(2).joinToString("\n"), saved[1])
                    })
                    else -> state
                }
            }
        }
        assertEquals(listOf(WorkDestination.CONNECT, WorkDestination.FILE), reader.importPage().destinations)
        assertEquals(0, reads); assertFalse(file.exists())
        linked = true; blocked = WorkState.Disabled; assertTrue(reader.importPage().destinations.isEmpty())
        blocked = WorkState.Locked; assertTrue(reader.importPage().text.startsWith("Unlock")); assertEquals(0, reads)
        blocked = null; denied = true; assertTrue(WorkDestination.REPAIR in reader.importPage().destinations)
        assertFalse(file.exists()); assertEquals(0, bodies)
        denied = false; duplicate = true; assertEquals(listOf(id, other), reader.importPage().matches)
        assertEquals(0, bodies); assertFalse(file.exists())
        duplicate = false; corrupt = true; assertEquals(WorkReply.failed, reader.importPage()); corrupt = false
        val success = reader.importPage()
        assertEquals("Saved a read-only copy on this device.", success.text)
        assertEquals(listOf(WorkDestination.TAB), success.destinations)
        assertEquals(listOf(id, "Studio schedule", canary), file.readLines())
        assertFalse(success.text.contains(canary) || success.text.contains(id))
    }
}
