package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Chat export import and conversation-list following. Invented conversations only. */
class ChatExportTest {
    private val export = """[
      {"title":"[Test] Trail snacks","create_time":1763500000.5,"update_time":1763510000.0,"conversation_id":"conv-1","current_node":"n4",
       "mapping":{
         "root":{"id":"root","message":null,"parent":null},
         "n1":{"id":"n1","parent":"root","message":{"author":{"role":"system"},"content":{"content_type":"text","parts":["system prompt"]},"metadata":{"is_visually_hidden_from_conversation":true}}},
         "n2":{"id":"n2","parent":"n1","message":{"author":{"role":"user"},"content":{"content_type":"multimodal_text","parts":[{"content_type":"image_asset_pointer"},"What should I pack?"]}}},
         "n3":{"id":"n3","parent":"n2","message":{"author":{"role":"assistant"},"content":{"content_type":"text","parts":["An old answer"]}}},
         "n3b":{"id":"n3b","parent":"n2","message":{"author":{"role":"tool"},"content":{"content_type":"text","parts":["tool output"]}}},
         "n4":{"id":"n4","parent":"n2","message":{"author":{"role":"assistant"},"content":{"content_type":"text","parts":["Nuts, dates and water."]}}}
       }},
      {"title":"","update_time":1763400000,"conversation_id":"conv-2","current_node":"m1",
       "mapping":{"m1":{"id":"m1","parent":null,"message":{"author":{"role":"user"},"content":{"content_type":"text","parts":["Plan a [Test] picnic\nfor four"]}}}}},
      {"title":"empty","conversation_id":"conv-3","mapping":{}}
    ]"""

    @Test
    fun exportBecomesASpaceWithOnePagePerConversationAndTheShownBranch() {
        val pages = ChatExport.pages(export.byteInputStream(), 42L)
        assertEquals(3, pages.size) // space + two conversations; the empty one is skipped
        val space = pages[0]
        assertEquals(ChatExport.spaceId(), space.id)
        assertEquals(null, space.parent)
        val first = pages[1]
        assertEquals("[Test] Trail snacks", first.title)
        assertEquals(space.id, first.parent)
        assertEquals(space.id, first.space)
        assertEquals(NotePageFormat.PRIVACY_LOCAL, first.privacy)
        assertEquals(1763510000000L, first.updatedAt)
        assertTrue(first.body, first.body.contains("**You:** [image]\nWhat should I pack?"))
        assertTrue(first.body, first.body.contains("**ChatGPT:** Nuts, dates and water."))
        assertFalse(first.body, first.body.contains("old answer") || first.body.contains("system prompt") || first.body.contains("tool output"))
        assertTrue(first.body.startsWith("_2025-11-18_"))
        // No title: the first line of the first message. Newest first.
        assertEquals("Plan a [Test] picnic", pages[2].title)
        assertTrue(first.order < pages[2].order)
        // Stable ids: re-importing updates the same pages.
        assertEquals(pages.map { it.id }, ChatExport.pages(export.byteInputStream(), 99L).map { it.id })
        assertTrue(ChatExport.isExport("export/conversations.json") && ChatExport.isExport("Conversations.JSON"))
        assertFalse(ChatExport.isExport("notes.json"))
    }

    @Test
    fun chatGptDoesNotHaveABackgroundCaptureRoute() {
        val sites = WebSites.parse(File("src/main/assets/connectors/sites.json").readText())
        assertEquals(WebSites.DEFAULT, WebSites.match(sites, "https://chatgpt.com/"))
        for (url in listOf("https://chatgpt.com/c/test", "https://sub.ChatGPT.com./", "https://chat.openai.com/")) {
            assertFalse(url, WebUrls.permitsCapture(url))
        }
        assertTrue(WebUrls.permitsCapture("https://forum.example.test/c/test"))
    }

    @Test
    fun followsOnlySameSiteMatchingRowLinksAndChunksTheirText() {
        val chat = WebSiteProfile("forum.example.test", url = "https://forum.example.test/", extract = WebExtractHints(follow = "/c/", followMax = 8))
        val rows = listOf(
            WebRow("[Test] Trail snacks", "", "", 0, "https://forum.example.test/c/abc"),
            WebRow("[Test] Trail snacks dup", "", "", 0, "https://forum.example.test/c/abc"),
            WebRow("[Test] Settings", "", "", 0, "https://forum.example.test/settings"),
            WebRow("[Test] Elsewhere", "", "", 0, "https://other.test/c/zzz"),
            WebRow("[Test] Picnic", "", "", 0, "https://forum.example.test/c/def"),
        )
        assertEquals(listOf("https://forum.example.test/c/abc", "https://forum.example.test/c/def"), WebLists.followable(rows, chat.extract, chat.url).map { it.href })
        assertTrue(WebLists.followable(rows, WebSites.DEFAULT.extract, chat.url).isEmpty())
        val items = WebLists.followItems("w-1", rows[0], "Q\n\n\n\nA " + "x".repeat(4000), 0L)
        assertEquals(3, items.size)
        assertEquals(WebLists.thread("[Test] Trail snacks"), items[0].thread)
        assertEquals(WebLists.thread("[Test] Trail snacks") + "#1", items[1].thread)
        assertTrue(items[0].preview.startsWith("Q\n\nA "))
        assertEquals("https://forum.example.test/c/abc", items[0].url)
        // Rows with only a title are still items (findable by title).
        val listed = WebLists.items("w-1", rows.take(1), chat.url, 0L, java.time.ZoneOffset.UTC, false)
        assertEquals("[Test] Trail snacks", listed.single().preview)
    }
}
