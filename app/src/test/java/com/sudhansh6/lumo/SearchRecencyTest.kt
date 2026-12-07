package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchRecencyTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    @Test fun recentMessageBeatsOldWithSameMatch() {
        val old = SearchHit("sms:1", "[Test] Flight", "[Test] old", "sms", lexicalScore = 1f, at = now - 40 * day)
        val fresh = SearchHit("sms:2", "[Test] Flight", "[Test] new", "sms", lexicalScore = 1f, at = now - day)
        assertEquals("sms:2", HybridRanking.merge(listOf(old, fresh), emptyList(), now = now).first().id)
    }

    @Test fun oldExactMatchStillBeatsWeakRecentMatch() {
        val exact = SearchHit("email:1", "[Test] Flight", "", "email", lexicalScore = 1f, at = now - 60 * day)
        val weak = SearchHit("email:2", "[Test] Other", "", "email", lexicalScore = 0.3f, at = now)
        assertEquals("email:1", HybridRanking.merge(listOf(weak, exact), emptyList(), now = now).first().id)
    }

    @Test fun nearUpcomingEventBeatsFarAndPast() {
        val soon = SearchHit("calendar:1:${now + day}", "[Test] Trip", "", "calendar", lexicalScore = 1f)
        val far = SearchHit("calendar:2:${now + 60 * day}", "[Test] Trip", "", "calendar", lexicalScore = 1f)
        val past = SearchHit("calendar:3:${now - 10 * day}", "[Test] Trip", "", "calendar", lexicalScore = 1f)
        assertEquals(listOf("calendar:1:${now + day}", "calendar:2:${now + 60 * day}", "calendar:3:${now - 10 * day}"),
            HybridRanking.merge(listOf(past, far, soon), emptyList(), now = now).map { it.id })
    }

    @Test fun timelessSourcesDoNotDecay() {
        assertEquals(1f, HybridRanking.recency(SearchHit("contact:1", "[Test] Ava", "", "contacts", at = now - 900 * day), now))
        assertTrue(HybridRanking.recency(SearchHit("sms:1", "[Test] Ava", "", "sms", at = now - 900 * day), now) >= 0.4f)
    }
}
