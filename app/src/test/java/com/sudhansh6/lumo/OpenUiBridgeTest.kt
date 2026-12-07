package com.sudhansh6.lumo

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class OpenUiBridgeTest {
    @Test fun queryRunsTheToolAndAnswersThePage() {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val scripts = mutableListOf<String>()
        val opened = mutableListOf<String>()
        val asked = mutableListOf<String>()
        val bridge = OpenUiBridge(CoroutineScope(Dispatchers.Unconfined),
            tool = { id, args -> calls += id to args; buildJsonObject { put("url", "[Test] https://example.com") } },
            open = { opened += it }, ask = { asked += it })
        bridge.script = { scripts += it }

        bridge.handle("ui.query", """{"id":3,"tool":"flights","args":{"from":"OAK"}}""")
        assertEquals("flights", calls.single().first)
        assertEquals("OAK", calls.single().second["from"]!!.jsonPrimitive.content)
        assertEquals("""LumoOpenUI.answer(3, {"url":"[Test] https://example.com"})""", scripts.single())

        bridge.handle("ui.open", """{"url":"https://example.com"}""")
        bridge.handle("ui.ask", """{"text":"${"a".repeat(400)}"}""")
        bridge.handle("ui.height", """{"h":99999}""")
        bridge.handle("ui.query", "not json")
        assertEquals(listOf("https://example.com"), opened)
        assertEquals(300, asked.single().length)
        assertEquals(4_000, bridge.height)
        assertEquals(1, scripts.size)
    }

    @Test fun failedToolAnswersNullAndContentIsEscaped() {
        assertEquals("LumoOpenUI.answer(1, null)", OpenUiBridge.answer(1, null))
        val html = OpenUiBridge.content("root = Stack([Text(\"</div><script>\")])", mapOf("\$from" to "\"x\""))
        assertFalse(html.contains("<script>"))
        assertEquals(1, Regex("</div>").findAll(html).count())
        assertFalse(html.contains("\"x\""))
    }
}
