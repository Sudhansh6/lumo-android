package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveProviderPolicyTest {
    private val gemini = AiProviderKind.GEMINI
    private val openAi = AiProviderKind.OPENAI
    private val both = CloudConsent(true, setOf(CloudSource.ASK), setOf(gemini, openAi))
    private val settings = AiSettings(providerPreset = "Gemini", baseUrl = ProviderPresets.baseUrl("Gemini"),
        apiKey = "fake-google", model = "fake-text", openAiKey = "fake-openai")

    @Test fun geminiLiveDoesNotRequireATextOrTranscriptionModel() {
        val cfg = checkNotNull(LiveProviderPolicy.config(gemini, settings.copy(model = "", transcribeModel = null,
            geminiLiveModel = "models/gemini-native-audio")))
        assertEquals("models/gemini-native-audio", cfg.settings.geminiLiveModel)
    }

    @Test fun legacyInstallKeepsGeminiAndDoesNotMigrateMicrophoneConsent() {
        val previous = CloudConsent.restore(1, true, CloudSource.ASK.bit)
        val grants = setOf("live_microphone") // The entire pre-upgrade microphone grant store.
        assertEquals(gemini, LiveProviderPolicy.selected(null))
        assertTrue(LiveProviderPolicy.allowed(gemini, gemini, previous, grants::contains))
        assertFalse(LiveProviderPolicy.allowed(openAi, openAi, previous, grants::contains))
        // Even explicit OpenAI text consent and selecting OpenAI cannot transfer the old grant.
        assertFalse(LiveProviderPolicy.allowed(openAi, openAi, both, grants::contains))
        assertEquals("fake-google", LiveProviderPolicy.config(gemini, settings)?.apiKey)
    }

    @Test fun onlyTheSelectedProviderAndItsOwnGrantAndSourceAreSufficient() {
        val grant = setOf(LiveProviderPolicy.microphoneKey(openAi))
        val allowed = { selected: AiProviderKind?, consent: CloudConsent -> LiveProviderPolicy.allowed(openAi, selected, consent, grant::contains) }
        assertTrue(allowed(openAi, both))
        assertFalse(allowed(gemini, both))
        assertFalse(allowed(null, both))
        assertFalse(allowed(openAi, both.copy(enabled = false)))
        assertFalse(allowed(openAi, both.copy(sources = setOf(CloudSource.NOTES))))
        assertFalse(allowed(openAi, both.copy(providers = setOf(gemini))))
        assertFalse(LiveProviderPolicy.allowed(gemini, gemini, both, grant::contains))
    }

    @Test fun openAiNeedsOnlyItsOwnKeyAndReceivesNoOtherProviderCredentials() {
        val cfg = checkNotNull(LiveProviderPolicy.config(openAi, settings.copy(baseUrl = "", model = "")))
        assertEquals("fake-openai", cfg.settings.openAiKey)
        assertEquals("", cfg.apiKey)
        assertEquals("", cfg.settings.apiKey)
        assertEquals("https://api.openai.com/v1", cfg.baseUrl)
    }

    @Test fun liveConstructsOnlyThePinnedTransportEvenWhenItsFactoryFails() {
        for (kind in AiProviderKind.entries.filter { it.supportsLive }) {
            val route = LiveRoute(kind, checkNotNull(LiveProviderPolicy.config(kind, settings)))
            assertEquals(kind, route.transport(gemini = { gemini }, openAi = { openAi }))
            val invoked = mutableListOf<AiProviderKind>()
            runCatching { route.transport(gemini = { invoked.add(gemini); error("fake") }, openAi = { invoked.add(openAi); error("fake") }) }
            assertEquals(listOf(kind), invoked)
        }
    }

    @Test fun openAiRechecksLockGrantAndSessionIdentityWhileGeminiKeepsItsScreenOffContract() {
        val route = LiveRoute(openAi, checkNotNull(LiveProviderPolicy.config(openAi, settings)))
        var unlocked = true
        var granted = true
        val current = { route.active(true, { unlocked }, { granted }) }
        assertTrue(current())
        unlocked = false
        assertFalse(current())
        assertTrue(LiveRoute(gemini, checkNotNull(LiveProviderPolicy.config(gemini, settings))).active(true, { unlocked }, { granted }))
        unlocked = true; granted = false
        assertFalse(current())
        assertFalse(route.active(false, { true }, { true }))
    }

    @Test fun missingKeysAndUnknownSelectionsNeverFallBack() {
        assertNull(LiveProviderPolicy.selected("other"))
        assertNull(LiveProviderPolicy.selected(AiProviderKind.OPENROUTER.name))
        assertNull(LiveProviderPolicy.config(AiProviderKind.OPENROUTER, settings))
        assertNull(LiveProviderPolicy.config(openAi, settings.copy(openAiKey = " ")))
        assertNull(LiveProviderPolicy.config(gemini, settings.copy(apiKey = "")))
        assertEquals(openAi, LiveProviderPolicy.selected(openAi.name))
    }
}
