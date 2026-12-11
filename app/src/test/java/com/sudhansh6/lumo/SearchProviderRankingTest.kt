package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchProviderRankingTest {
    @Test fun calendarWindowIsFutureOnlyAndStopsAtNinetyDays() {
        val now = 1_800_000_000_000L
        val window = SearchProviderRules.CALENDAR_WINDOW_MS
        assertFalse(SearchProviderRules.inCalendarWindow(now - 1, now))
        assertTrue(SearchProviderRules.inCalendarWindow(now, now))
        assertTrue(SearchProviderRules.inCalendarWindow(now + window, now))
        assertFalse(SearchProviderRules.inCalendarWindow(now + window + 1, now))
        assertNull(SearchProviderRules.calendar(1, now + 1, "Synthetic", now + 2, "", "", "", now, TestData.CALENDAR))
    }

    @Test fun smsRowsHaveStableIdsAndDropSecurityCodes() {
        val safe = SearchProviderRules.sms(42, "+15551234567", "The package arrives tomorrow", 1234, "Received")
        assertNotNull(safe)
        assertEquals("sms:42", safe!!.hit.id)
        assertEquals("sms", safe.hit.source)
        assertNull(SearchProviderRules.sms(43, "Bank", "Your one-time code is 123456", 1235, "Received"))
    }

    @Test fun callAndContactRowsUseStableSourceIds() {
        val call = SearchProviderRules.call(9, "Alex", "+15550001111", 100, 20, "Incoming call")
        val contact = SearchProviderRules.contact(7, "Alex", listOf("+15550001111"), "content://contacts/lookup")
        assertEquals("call_log:9", call.hit.id)
        assertEquals("call_log", call.hit.source)
        assertEquals("contact:7", contact.hit.id)
        assertEquals("contacts", contact.hit.source)
    }

    @Test fun perKindWeightChangesOrderingAndFeedbackBoostDecays() {
        val now = 1_800_000_000_000L
        val sms = SearchHit("sms:1", "Text", "matching", "sms", lexicalScore = 0.7f)
        val note = SearchHit("note:1", "Note", "matching", "notes", lexicalScore = 0.7f)
        val weighted = SearchRanking.rank(listOf(note, sms), emptyList(), mapOf("sms" to 1.2, "notes" to 0.8), now, 2)
        assertEquals("sms:1", weighted.first().id)
        assertEquals("sms:1", HybridRanking.merge(weighted, emptyList()).first().id)

        val recent = SearchFeedbackEvent(sms.id, sms.source, SearchFeedbackAction.OPENED, now)
        val old = recent.copy(atMillis = now - 42L * 24 * 60 * 60 * 1_000)
        assertTrue(SearchRanking.score(sms, listOf(recent), emptyMap(), now) > SearchRanking.score(sms, listOf(old), emptyMap(), now))
    }

    @Test fun nightlyFitUsesPositiveFeedbackAndDisregardsPreviouslyIgnoredQueries() {
        val now = 1_800_000_000_000L
        val events = listOf(
            SearchFeedbackEvent("sms:1", "sms", SearchFeedbackAction.OPENED, now),
            SearchFeedbackEvent("sms:2", "sms", SearchFeedbackAction.USED_BY_AGENT, now),
            SearchFeedbackEvent("note:1", "notes", SearchFeedbackAction.IGNORED, now)
        )
        val fitted = SearchRanking.fitWeights(events, mapOf("call_log" to 0.9), setOf("sms", "notes", "call_log"), now)
        assertTrue(fitted.getValue("sms") > 1.0)
        assertEquals(1.0, fitted.getValue("notes"), 0.0001)
        assertEquals(0.9, fitted.getValue("call_log"), 0.0001)
    }

    @Test fun legacyQueryReplacementDoesNotPenalizeTheResult() {
        val now = 1_800_000_000_000L
        val hit = SearchHit("sms:2", "Text", "", "sms", lexicalScore = 0.7f)
        val legacy = SearchFeedbackEvent(hit.id, hit.source, SearchFeedbackAction.IGNORED, now)
        assertEquals(SearchRanking.score(hit, emptyList(), emptyMap(), now),
            SearchRanking.score(hit, listOf(legacy), emptyMap(), now), 0.0001)
    }

    @Test fun newPrivateKindsHaveExplicitCloudConsentBits() {
        val selected = CloudConsent.restore(
            CloudConsent.VERSION,
            enabled = true,
            sources = CloudSource.CONTACTS.bit or CloudSource.SMS.bit or CloudSource.CALL_LOG.bit or CloudSource.APP_SESSIONS.bit or CloudSource.COARSE_PLACE.bit
        )
        assertEquals(setOf(CloudSource.CONTACTS, CloudSource.SMS, CloudSource.CALL_LOG, CloudSource.APP_SESSIONS, CloudSource.COARSE_PLACE), selected.sources)
    }
}
