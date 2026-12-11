package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudConsentTest {
    private class FakeHttp {
        var requests = 0
        fun post() { requests++ }
    }

    @Test fun oldConsentIsResetAndDefaultOffNeverInvokesHttpForAnySource() {
        val fake = FakeHttp()
        val statuses = mutableListOf<String>()
        val migrated = CloudConsent.restore(version = 0, enabled = true, sources = 15)
        assertFalse(migrated.enabled)
        assertEquals(emptySet<CloudSource>(), migrated.sources)
        val gate = CloudRequestGate({ migrated }, { statuses.add(it) })
        for (source in CloudSource.entries) {
            val blocked = assertThrows(CloudRequestBlocked::class.java) { gate.request(setOf(source), fake::post) }
            assertEquals("consent_off", blocked.status)
        }
        assertEquals(List(CloudSource.entries.size) { "consent_off" }, statuses)
        assertEquals(0, fake.requests)
    }

    @Test fun agentLabelPreservesExistingChatAndVoiceConsent() {
        val consent = CloudConsent.restore(1, enabled = true, sources = 8, providers = AiProviderKind.OPENROUTER.bit)
        assertEquals(setOf(CloudSource.ASK), consent.sources)
        assertEquals(setOf(AiProviderKind.OPENROUTER), consent.providers)
        assertEquals("Agent chats and voice transcripts", CloudSource.ASK.label)
        assertTrue(CloudSource.ASK in CloudSource.notHome)
    }

    @Test fun turningConsentOffAfterAdmissionStopsTheTransport() {
        val fake = FakeHttp()
        val sources = setOf(CloudSource.ASK)
        var consent = CloudConsent(true, sources)
        val gate = CloudRequestGate({ consent })
        gate.requireConsent(sources) // admitted before being queued
        consent = CloudConsent()
        assertThrows(CloudRequestBlocked::class.java) { gate.request(sources, fake::post) }
        assertEquals(0, fake.requests)
    }

    @Test fun aHomeRequestWithAnUnapprovedSourceDoesNotReachTheClient() {
        val fake = FakeHttp()
        val gate = CloudRequestGate({ CloudConsent(true, setOf(CloudSource.CALENDAR), setOf(AiProviderKind.OPENROUTER)) })
        val denied = assertThrows(CloudRequestBlocked::class.java) {
            gate.request(setOf(CloudSource.CALENDAR, CloudSource.NOTIFICATIONS), fake::post)
        }
        assertEquals("source_off", denied.status)
        assertEquals(0, fake.requests)
        gate.request(setOf(CloudSource.CALENDAR), AiProviderKind.OPENROUTER, fake::post)
        assertEquals(1, fake.requests)
    }

    @Test fun legacyGeminiTransportCannotUseOpenAiConsent() {
        val fake = FakeHttp()
        val sources = setOf(CloudSource.ASK)
        var consent = CloudConsent(true, sources)
        val gate = CloudRequestGate({ consent })
        gate.requireConsent(sources)
        consent = CloudConsent(true, sources, setOf(AiProviderKind.OPENAI))
        gate.requireSources(sources) // Routing may still choose the explicitly granted OpenAI route.
        assertEquals("provider_off", assertThrows(CloudRequestBlocked::class.java) { gate.request(sources, fake::post) }.status)
        assertEquals(0, fake.requests)
        gate.request(sources, AiProviderKind.OPENAI, fake::post)
        assertEquals(1, fake.requests)
    }

    @Test fun previouslySavedSourceGrantsDoNotIncludeHomeInstructions() {
        val previousMask = 511 // Every source in the old version-1 settings.
        val old = CloudConsent.restore(CloudConsent.VERSION, true, previousMask)
        val expanded = CloudConsent.restore(CloudConsent.VERSION, true, previousMask or CloudSource.HOME_STEERING.bit)
        assertFalse(CloudSource.HOME_STEERING in old.sources)
        assertEquals(old.sources + CloudSource.HOME_STEERING, expanded.sources)
    }

    @Test fun revokingHomeInstructionsBlocksAQueuedPayloadEvenWhenCalendarRemainsGranted() {
        val fake = FakeHttp()
        val sources = setOf(CloudSource.CALENDAR, CloudSource.HOME_STEERING)
        var consent = CloudConsent(true, sources, setOf(AiProviderKind.OPENROUTER))
        val gate = CloudRequestGate({ consent })
        gate.requireConsent(sources, AiProviderKind.OPENROUTER)
        consent = CloudConsent(true, setOf(CloudSource.CALENDAR), setOf(AiProviderKind.OPENROUTER))
        val denied = assertThrows(CloudRequestBlocked::class.java) { gate.request(sources, fake::post) }
        assertEquals("source_off", denied.status)
        assertEquals(0, fake.requests)
    }

    @Test fun aLocalOnlyOrRedactAssessmentHasNoCloudApproval() {
        for (verdict in listOf(PrivacyVerdict.LOCAL_ONLY, PrivacyVerdict.REDACT, PrivacyVerdict.DROP)) {
            assertEquals(null, PrivacyAssessment(verdict).cloudAllow())
        }
    }
}
