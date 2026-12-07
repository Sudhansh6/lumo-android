package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

class PhoneSearchTest {
    private fun app(id: String, title: String) = SearchHit("app:$id", title, "", "apps", "app:$id", 1f)
    private val lumo = app("com.sudhansh6.lumo/com.sudhansh6.lumo.DialerActivity", "Lumo Phone")
    private val samsung = app("com.samsung.android.dialer/.DialtactsActivity", "System phone")
    private val similar = app("com.example/.Dialer", "Lumo Phonebook")

    @Test fun exactNamesPinTheExplicitAppAfterFeedbackSemanticOrCandidateTruncation() {
        val hits = listOf(samsung, similar, app("com.example/.Phone", "Phone"), lumo)
        val feedback = List(100) { SearchFeedbackEvent(samsung.id, "apps", SearchFeedbackAction.OPENED, 1000) }
        val ranked = SearchRanking.rank(hits, feedback, emptyMap(), 1000, 1)
        assertEquals(listOf(samsung.id), ranked.map { it.id })
        for (alias in listOf(" PHONE ", "Lumo Phone", "dialer")) {
            assertEquals(listOf(lumo), PhoneSearch.finish(alias, lumo, ranked, 1))
            val semantic = SearchHit("note:1", "Phone", "", "notes", lexicalScore = 1f, semanticScore = 1f, rankingBoost = 50f)
            val merged = SearchMeaning.merge(hits, listOf(semantic), setOf("notes"), 1)
            assertEquals(listOf(semantic), merged)
            assertEquals(listOf(lumo), PhoneSearch.finish(alias, lumo, merged, 1))
            assertEquals(listOf(lumo, samsung, similar), PhoneSearch.finish(alias, lumo, listOf(samsung, lumo, similar), 4))
        }
    }

    @Test fun noBroadAliasesOrLeaksIntoSourceFilteredSearch() {
        for (q in listOf("phonebook", "microphone", "dialer plus", "Lumo", "contact", "call", "phone number", "")) {
            assertFalse(q, PhoneSearch.requested(q))
            assertEquals(listOf(similar), PhoneSearch.finish(q, lumo, listOf(similar), 1))
        }
        assertEquals(emptyList<SearchHit>(), PhoneSearch.finish("phone", null, emptyList(), 5))
    }

    @Test fun systemPhoneKeepsItsOwnTargetAndDoesNotRenameContactsOrCompetingApps() {
        val oem = "com.samsung.android.dialer"
        val phone = samsung.copy(title = "Phone", body = oem)
        val contacts = app("$oem/.Contacts", "Contacts").copy(body = oem)
        val thirdParty = app("com.example/.Phone", "Phone").copy(body = "com.example")
        val installed = listOf(contacts, thirdParty, phone)
        val labeled = PhoneSearch.labelSystem(installed, oem) { error("should use the Phone activity") }
        assertEquals(listOf(contacts, thirdParty, phone.copy(title = "System phone")), labeled)
        assertEquals(installed, PhoneSearch.labelSystem(installed, null) { error("no system package") })
        val localized = phone.copy(title = "Téléphone")
        assertEquals("System phone", PhoneSearch.labelSystem(listOf(contacts, localized), oem) { localized.path }.last().title)
    }

    @Test fun onlySafeTelephoneHistoryCanPrefillAKeypad() {
        fun row(path: String, source: String = "call_log") = SearchHit("call_log:1", "Caller", "", source, path)
        assertEquals("+447700900123", SearchOpen.callHistoryNumber(row("tel:+44 (7700) 900-123")))
        assertNull(SearchOpen.callHistoryNumber(row("tel:123456", "files")))
        for (path in listOf("sip:name@host", "https://example.com", "tel:", "tel:-1", "tel:-2", "tel:-3", "tel://123456", "tel:123456#", "tel:*67 123456", "tel:123456%23", "tel:123456;postd=1")) {
            assertNull(path, SearchOpen.callHistoryNumber(row(path)))
        }
    }
}
