package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class AskThreadSnapshotTest {
    @Test fun aRestartRestoresAnEntrySearchAndFollowUpsWithoutReplayingActions() {
        val search = ArchivedSearch(listOf(ArchivedSearch.Row("Lumo settings", "", "settings")))
        val first = AskTurn(1, AskRole.USER, "open settings", directlySubmitted = true, archivedSearch = search)
        val reply = AskTurn(2, AskRole.LUMO, "Settings are available.", cue = MomentAction.AppCue(
            "Open Maps", "com.google.android.apps.maps", deepLink = "https://example.test/private-route", prefill = MomentPrefill(""), reason = "Test"))
        val follow = AskTurn(3, AskRole.USER, "No, the sound settings.", directlySubmitted = true)
        assertTrue(AskSearchEntry.shouldShow(emptyList()))
        assertFalse(AskSearchEntry.shouldShow(listOf(first)))
        val serialized = requireNotNull(AskThreadSnapshot.encode(listOf(first, reply, follow), scoped = false))
        assertFalse(serialized.contains("private-route"))
        val restored = AskThreadSnapshot.decode(serialized)
        assertEquals(listOf("open settings", "Settings are available.", "No, the sound settings."), restored.map { it.text })
        assertEquals(search, restored.first().archivedSearch)
        assertNull(restored[1].cue)
        assertNull(restored[1].archivedAppCue)
        assertFalse(AskSearchEntry.shouldShow(restored))
        assertTrue(AskSearchEntry.shouldShow(restored, fromLauncherSearch = true))
        assertEquals(listOf(first.text, follow.text), AskProtocol.cloudUserTurns(restored).map { it.text })
    }

    @Test fun privatePhoneTurnsAndScopedCloudHistoryStayOut() {
        val private = AskTurn(1, AskRole.USER, "[Test] Private call", phonePrivate = true)
        val scoped = AskTurn(2, AskRole.USER, "[Test] Trip", directlySubmitted = true)
        assertNull(AskThreadSnapshot.encode(listOf(private), scoped = false))
        val serialized = requireNotNull(AskThreadSnapshot.encode(listOf(private, scoped), scoped = true))
        assertFalse(serialized.contains("Private call"))
        val restored = AskThreadSnapshot.decode(serialized)
        assertTrue(restored.single().localOnly)
        assertTrue(AskProtocol.cloudUserTurns(restored).isEmpty())
    }

    @Test fun homeRendersChatAsResumeAndAnOrdinaryPageAsNotes() {
        val now = ZonedDateTime.of(2026, 12, 13, 10, 0, 0, 0, ZoneId.of("UTC"))
        val local = LocalHome(pages = listOf(PageChip("", null, "Continue Agent chat", activeChat = true),
            PageChip("p-test-one", null, "[Test] Page")))
        val html = HomeRenderer.render(now, local)
        assertTrue(html.contains("data-action=\"agent.resume\""))
        assertTrue(html.contains("data-action=\"page.open\" data-id=\"p-test-one\""))
    }
}
