package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class BrainTest {
    private val now = Instant.parse("2026-11-18T12:00:00Z")

    @Test
    fun contextCapsNotificationsAndTrimsOldestFirst() {
        val notifications = (0..4).map { i ->
            ContextNotification("p$i", "app$i", "title$i", "x".repeat(600), "", "", "", now.minusSeconds((4 - i) * 60L).toEpochMilli(), "key$i")
        }
        val selected = ContextBuilder.selectNotifications(notifications + notifications.last(), now)
        assertEquals(5, selected.size)
        assertEquals(400, selected.first().text.length)
        val bundle = ContextBuilder.build(now, notifications, emptyList(), emptyList(), "{}", maxChars = 1100)
        assertTrue(bundle.length <= 1100)
        assertTrue(bundle.contains("app4"))
        assertFalse(bundle.contains("app0"))
    }

    @Test
    fun contextDropsOutOfWindowAndCapsAt150() {
        val items = (0..160).map { i -> ContextNotification("p", "a$i", "", "", "", "", "", now.minusSeconds(i.toLong()).toEpochMilli(), "k$i") }
        val tooOld = items + ContextNotification("old", "old", "", "", "", "", "", now.minusSeconds(73 * 3600).toEpochMilli(), "old")
        val result = ContextBuilder.selectNotifications(tooOld, now)
        assertEquals(150, result.size)
        assertFalse(result.any { it.pkg == "old" })
    }

    @Test
    fun agentPromptDoesNotRequestRawMemoryFileOperations() {
        assertFalse(BrainResponseParser.instructions.contains("memory_ops"))
        assertFalse(BrainResponseParser.instructions.contains("MEMORY.JSON"))
    }

    @Test fun parsesSkillsMemoriesCollectionsAndContextButNeverFlagsOrViews() {
        val parsed = BrainResponseParser.decode("""{"skills":[],"memories":[{"id":"test","title":"[Test] Preference","text":"[Test] Prefer quiet","category":"prefs"}],"collections":["[Test] Trip"],"context":"[Test] Travelling"}""")
        assertEquals("test", parsed.memories.single().id)
        assertEquals(listOf("[Test] Trip"), parsed.collections)
        assertNull(BrainResponseParser.parse("""{"flags":[]}"""))
        assertNull(BrainResponseParser.parse("""{"view":{"version":2}}"""))
    }
    @Test fun invalidAgentOutputKeepsThePreviousState() {
        assertNull(BrainResponseParser.parse("[Test] not JSON"))
        assertNull(BrainResponseParser.parse("""{"memories":[{"id":"../unsafe","title":"[Test]","text":"[Test]"}]}"""))
    }
}
