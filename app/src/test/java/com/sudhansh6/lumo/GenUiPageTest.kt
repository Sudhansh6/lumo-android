package com.sudhansh6.lumo

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class GenUiPageTest {
    @Test fun `cached frame restores its exact actions and cannot cross a source scope`() {
        val cue = MomentAction.AppCue("[Test] Directions", "test.maps", null, MomentPrefill("[Test] Studio"), "[Test] Meeting")
        val page = GenUiPage.HomePage("<main>[Test] Home</main>", Long.MAX_VALUE, mapOf("c0" to cue), "[Test] scope")
        val restored = Json.decodeFromString(GenUiPage.HomePage.serializer(),
            Json.encodeToString(GenUiPage.HomePage.serializer(), page))
        assertEquals(page, restored.forScope("[Test] scope"))
        assertEquals(cue, restored.cues["c0"])
        assertNull(restored.forScope("[Test] changed grant"))
    }

    @Test fun `cached HTML never persists skill inputs or revives stale skill actions`() {
        val hit = SkillHit(Skill("test-skill", "[Test] Reply", listOf(SkillMatch(source = "notification")), SkillShow("needs")),
            listOf(Item("test-message", "notification", text = "[Test] transient source body", at = 123L)))
        val page = GenUiPage.HomePage("<main>[Test] Home</main>", null, emptyMap(), "[Test] scope", listOf(hit))
        val encoded = Json.encodeToString(GenUiPage.HomePage.serializer(), page)
        val restored = Json.decodeFromString(GenUiPage.HomePage.serializer(), encoded)
        assertFalse(encoded.contains("transient source body"))
        assertTrue(restored.skills.isEmpty())
        assertEquals(page.copy(skills = emptyList()), restored)
    }
}
