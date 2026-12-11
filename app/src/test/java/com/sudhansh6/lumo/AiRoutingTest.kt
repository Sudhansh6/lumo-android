package com.sudhansh6.lumo

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AiRoutingTest {
    @Test fun textAndDecisionsUseOnlyOpenRouterWithoutAnyDirectFallback() {
        val direct = AiSettings(apiKey = "[Test] Google key", openAiKey = "[Test] OpenAI key")
        assertNull(AiRouter.ask(direct))
        assertNull(AiRouter.decisions(direct))
        assertTrue(AiRouter.homeRoutes(direct).isEmpty())
        assertNull(AiRouter.route(AiProviderKind.GEMINI, direct))
        assertNull(AiRouter.route(AiProviderKind.OPENAI, direct))
        val configured = direct.copy(openRouterKey = "[Test] router key")
        assertEquals(AiProviderKind.OPENROUTER, AiRouter.ask(configured)?.kind)
        assertEquals(AiProviderKind.OPENROUTER, AiRouter.decisions(configured)?.kind)
        assertEquals("openai/gpt-6-luna", AiRouter.ask(configured)?.model)
        assertEquals(ThinkingLevel.LOW, AiRouter.ask(configured)?.thinking)
        assertEquals("openai/gpt-6-luna", AiRouter.homeRoutes(configured).single().model)
        assertEquals("openai/gpt-6-luna", AiRouter.automaticRoute(configured)?.model)
        assertEquals(ThinkingLevel.LOW, AiRouter.automaticRoute(configured)?.thinking)
        assertEquals("openai/gpt-6.2-sol", AiRouter.authoring(configured)?.model)
        assertEquals(AiRouter.authoring(configured)?.model, AiRouter.ask(configured, AskMode.REASONING)?.model)
        val custom = configured.copy(openRouterAskModel = "[Test] ask", openRouterAutomaticModel = "[Test] automatic", openRouterModel = "[Test] reasoning")
        assertEquals("[Test] ask", AiRouter.ask(custom)?.model)
        assertEquals("[Test] ask", AiRouter.homeRoutes(custom).single().model)
        assertEquals("[Test] reasoning", AiRouter.ask(custom, AskMode.REASONING)?.model)
        assertNull(AiRouter.decisions(configured.copy(openRouterDecisionsModel = "")))
    }

    @Test fun threeTextRolesShareOnlyTheSmallModelAndCapBackgroundEffort() {
        val original = AiSettings(openRouterKey = "[Test] key", openRouterAutomaticModel = "[Test] old background",
            openRouterModel = "[Test] reasoning", openRouterThinking = ThinkingLevel.HIGH, openRouterDecisionsModel = "")
        val selected = ModelRoles.small.withModel(original, "[Test] small").copy(openRouterAskThinking = ThinkingLevel.HIGH)
        assertEquals(listOf("Small", "Reasoning", "Classifier"), ModelRoles.all.map { it.title })
        assertEquals("[Test] small", AiRouter.ask(selected)?.model)
        assertEquals(ThinkingLevel.HIGH, AiRouter.ask(selected)?.thinking)
        assertEquals("[Test] small", AiRouter.automaticRoute(selected)?.model)
        assertEquals(ThinkingLevel.LOW, AiRouter.automaticRoute(selected)?.thinking)
        assertEquals("[Test] reasoning", AiRouter.authoring(selected)?.model)
        assertEquals(ThinkingLevel.HIGH, AiRouter.authoring(selected)?.thinking)
        assertNull(AiRouter.decisions(selected))
        assertNull(AiRouter.automaticRoute(selected.copy(openRouterAskModel = "openai/gpt-5-pro")))
        assertNull(AiRouter.automaticRoute(selected.copy(openRouterKey = "")))
    }

    @Test fun configuredRouteKeepsItsModelAndReportsFailureWithoutRetry() = runBlocking {
        val error = AiErrors.http(AiProviderKind.OPENROUTER, 402)
        var calls = 0
        val provider = object : AiProvider {
            override val kind = AiProviderKind.OPENROUTER
            override fun stream(request: AiRequest) = flowOf(error).also {
                calls++
                assertEquals("[Test] model", request.model)
                assertEquals(ThinkingLevel.HIGH, request.thinking)
            }
        }
        val route = AiRouter.Route(provider, "[Test] model", ThinkingLevel.HIGH)
        assertEquals(listOf(error), route.stream(AiRequest("", "[Test] system", emptyList())).toList())
        assertEquals(1, calls)
    }

    @Test fun consentNamesProvidersAndOldGrantsStayGeminiOnlyForLive() {
        assertEquals(setOf(AiProviderKind.GEMINI), CloudConsent.restore(CloudConsent.VERSION, true, CloudSource.ASK.bit).providers)
        val gate = CloudRequestGate({ CloudConsent(true, setOf(CloudSource.ASK), AiProviderKind.entries.toSet()) })
        gate.requireConsent(setOf(CloudSource.ASK), AiProviderKind.GEMINI)
        for (kind in listOf(AiProviderKind.GEMINI, AiProviderKind.OPENAI)) {
            assertEquals("zdr_provider_required", assertThrows(CloudRequestBlocked::class.java) {
                gate.textRequest(setOf(CloudSource.ASK), kind) { fail("[Test] direct text must not leave") }
            }.status)
        }
    }

    @Test fun openAiPickerListsOnlyTextModels() {
        val ids = listOf("text-embedding-3-small", "whisper-1", "tts-1", "dall-e-3", "test-model-b", "gpt-image-1", "omni-moderation-latest", "test-model-a", "gpt-realtime")
        assertEquals(listOf("test-model-a", "test-model-b"), AiRouter.openAiTextModels(ids))
    }
}
