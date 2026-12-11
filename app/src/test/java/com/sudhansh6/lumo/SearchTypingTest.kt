package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

class SearchTypingTest {
    @Test fun shortAndPreciseLookupsStayLocalAndFast() {
        for (draft in listOf("maps", "api key", "flights sfo to portland next friday",
            "lease 2026 august addendum renewal updated monthly amount signed julian")) {
            assertEquals(draft, SearchTyping.Work.LOOKUP, SearchTyping.work(draft, false, null))
        }
        assertEquals(100L, SearchTyping.DEBOUNCE_MS)
    }

    @Test fun sentenceLikeDraftsNeverDoRetrievalUntilExplicitSearch() {
        val q = "Could you find the updated apartment lease from last month?"
        for (draft in listOf(q, "$q I think it was in my notes", "$q\nI have a second question")) {
            assertEquals(draft, SearchTyping.Work.ANSWER_ONLY, SearchTyping.work(draft, false, null))
        }
        val submitted = SearchTyping.explicitSearch(" $q ", false, null)!!
        assertEquals(q, submitted.text)
        assertEquals(SearchTyping.Work.LOOKUP, SearchTyping.work(q, false, submitted))
        assertEquals(SearchTyping.Work.ANSWER_ONLY, SearchTyping.work("$q Please use notes.", false, submitted))
        assertEquals(2, SearchTyping.explicitSearch(q, false, submitted)?.revision)
    }

    @Test fun imeCandidatesAreNeitherSearchedNorSubmittedAndBlankDoesNothing() {
        for (draft in listOf("", "     ", "map", "なにがある", "Could you find every note about this recurring meeting?")) {
            assertEquals(SearchTyping.Work.HOLD, SearchTyping.work(draft, true, null))
            assertNull(SearchTyping.explicitSearch(draft, true, null))
        }
        assertEquals(SearchTyping.Work.HOLD, SearchTyping.work("  ", false, null))
        assertEquals(SearchTyping.Work.LOOKUP, SearchTyping.work("地図", false, null))
    }

    @Test fun lateSemanticHitsAppendWithoutMovingAlreadyShownRows() {
        fun hit(id: String, body: String = id) = SearchHit(id, "[Test] $id", body, "notes")
        val lexical = listOf(hit("exact"), hit("same-title"))
        val late = listOf(hit("new"), hit("same-title", "updated body"), hit("exact"), hit("new"))
        val merged = SearchTyping.stableHits(lexical, late, keepMissing = true)
        assertEquals(listOf("exact", "same-title", "new"), merged.map { it.id })
        assertEquals("updated body", merged[1].body)
        val refreshed = SearchTyping.stableHits(merged, listOf(hit("extra"), hit("new"), hit("exact")), keepMissing = false)
        assertEquals(listOf("exact", "new", "extra"), refreshed.map { it.id })
    }

    @Test fun onlyCurrentDraftAndAuthorizedScopeCanDisplayOrPublish() {
        val initial = SearchPlan("hotel", "trip", setOf("1", "2"), true, 1, 0, 0, SearchTyping.Work.LOOKUP, 0)
        assertTrue(initial.canPublish(initial))
        for (changed in listOf(initial.copy(text = "hotel return"), initial.copy(focusId = "work"),
            initial.copy(scoped = false, onlyIds = null), initial.copy(onlyIds = setOf("2")), initial.copy(permissions = 2),
            initial.copy(work = SearchTyping.Work.ANSWER_ONLY))) {
            assertFalse(initial.sameScopeAndDraft(changed))
            assertFalse(initial.canPublish(changed))
        }
        assertFalse(initial.canPublish(null))
        val sameDraftLateRefresh = initial.copy(indexVersion = 1, appsVersion = 1)
        assertTrue(initial.sameScopeAndDraft(sameDraftLateRefresh))
        assertFalse(initial.canPublish(sameDraftLateRefresh))
        assertFalse(initial.canPublish(initial.copy(explicitRevision = 1)))
    }
}
