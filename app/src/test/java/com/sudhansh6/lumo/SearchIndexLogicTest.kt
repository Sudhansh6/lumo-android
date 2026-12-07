package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchIndexLogicTest {
    @Test fun sharedSearchKindsExcludeNotificationsButKeepSavedSources() {
        assertTrue("notification" !in SearchTool.KINDS)
        assertTrue(SearchTool.KINDS.containsAll(setOf("notes", "email", "web", "files", "apps")))
    }

    @Test fun ftsQueryUsesSafePrefixTerms() {
        assertEquals("\"running*\" AND \"plan*\"", FtsQueryBuilder.build("Running plan!"))
        assertEquals("", FtsQueryBuilder.build("?!"))
    }

    @Test fun naturalLanguageSearchDoesNotRequireGlueWordsInMail() {
        assertEquals("\"reservation*\" AND \"lantern*\"", FtsQueryBuilder.build("Where is my reservation for the lantern?"))
    }

    @Test fun scopedMeaningCanFindAnEmailWithoutAnExactMatchButRejectsNoise() {
        val mail = SearchHit("email:1", "[Test] Table booked", "Window seats at Alder Hall", "email", semanticScore = .83f)
        val web = SearchHit("web:1", "[Test] Restaurant", "Alder Hall reviews", "web", semanticScore = .95f)
        val irrelevant = SearchHit("email:2", "[Test] Parcel", "Tracking update", "email", semanticScore = .17f)
        val sources = SearchMeaning.sources(setOf("email"))
        assertEquals(listOf(mail), SearchMeaning.merge(emptyList(), listOf(web, irrelevant, mail), sources, 20))
        assertEquals(emptySet<String>(), SearchMeaning.sources(setOf("apps", "settings")))
        val exact = mail.copy(lexicalScore = .9f, semanticScore = null)
        assertEquals(listOf(mail.copy(lexicalScore = .9f)), SearchMeaning.merge(listOf(exact), listOf(mail), sources, 20))
    }

    @Test fun hybridMergeCombinesScoresDeduplicatesAndFilters() {
        val lexical = listOf(
            SearchHit("note:1", "Plan", "launch plan", "notes", lexicalScore = 0.9f),
            SearchHit("app:1", "Calendar", "calendar", "apps", lexicalScore = 0.6f)
        )
        val semantic = listOf(
            SearchHit("note:1", "Plan", "launch plan", "notes", semanticScore = 0.8f),
            SearchHit("note:2", "Trip", "travel", "notes", semanticScore = 0.9f)
        )
        val merged = HybridRanking.merge(lexical, semantic)
        assertEquals(3, merged.size)
        assertEquals(1, merged.count { it.id == "note:1" })
        assertEquals(0.8f, merged.first { it.id == "note:1" }.semanticScore!!, 0.0001f)
        assertTrue(HybridRanking.merge(lexical, semantic, sourceFilter = "notes").all { it.source == "notes" })
    }
}
