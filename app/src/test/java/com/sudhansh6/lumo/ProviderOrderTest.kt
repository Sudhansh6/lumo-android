package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderOrderTest {
    private val request = AiRequest("", "[Test]", emptyList(), sources = setOf(CloudSource.CALENDAR), json = true)
    private val done = AiDelta.Done("[Test] synthetic", AiUsage(), kotlinx.serialization.json.JsonArray(emptyList()))
    private val thread = AiDelta.Text("""{"skills":[],"memories":[],"collections":["[Test] Collection"],"context":""}""")

    private fun fake(kind: AiProviderKind, vararg output: AiDelta) = AiRouter.Route(object : AiProvider {
        override val kind = kind
        override fun stream(request: AiRequest) = kotlinx.coroutines.flow.flow {
            assertEquals("test-model", request.model)
            assertEquals(ThinkingLevel.MEDIUM, request.thinking)
            assertEquals(setOf(CloudSource.CALENDAR), request.sources)
            assertTrue(request.json)
            output.forEach { emit(it) }
        }
    }, "test-model", ThinkingLevel.MEDIUM)

    @Test fun reasoningAndBackgroundModelsUseOnlyOpenRouter() {
        val s = AiSettings(apiKey = "[Test] key", model = "gemini-test", openAiKey = "[Test] key", openAiModel = "gpt-test")
        assertTrue(AiRouter.homeRoutes(s).isEmpty())
        assertEquals(listOf(AiProviderKind.OPENROUTER), AiRouter.homeRoutes(s.copy(openRouterKey = "[Test] key")).map { it.provider.kind })
        assertEquals("openai/gpt-6-luna", AiRouter.automaticRoute(s.copy(openRouterKey = "[Test] key"))?.model)
        assertEquals(ThinkingLevel.LOW, AiRouter.automaticRoute(s.copy(openRouterKey = "[Test] key"))?.thinking)
        assertEquals("openai/gpt-6-luna", AiRouter.homeRoutes(s.copy(openRouterKey = "[Test] key")).single().model)
    }

    @Test fun homeKeepsTheSelectedProviderAndReportsFailureWithoutRepeatingItsRawMessage() = runBlocking {
        val progress = mutableListOf<String>()
        val reply = HomeCompose.generate(listOf(
            fake(AiProviderKind.OPENAI, AiDelta.Error(AiErrorKind.QUOTA, 429, "[Test] non-displayable provider details")),
            fake(AiProviderKind.GEMINI, thread, done)
        ), request, progress::add) as HomeCompose.Result.Failed
        assertEquals("OpenAI reached its request or usage limit. Home kept its current view.", reply.detail)
        assertTrue(progress.none { "Trying Gemini" in it })
    }

    @Test fun homeRejectsAnInvalidOrPartialViewWithoutTryingAnotherDestination() = runBlocking {
        for (invalid in listOf(arrayOf(AiDelta.Text("[]"), done), arrayOf(thread))) {
            val reply = HomeCompose.generate(listOf(fake(AiProviderKind.OPENAI, *invalid), fake(AiProviderKind.GEMINI, thread, done)), request) {}
            assertTrue(reply is HomeCompose.Result.Failed && reply.detail.endsWith("Home kept its current view."))
        }
    }

    @Test fun homeDoesNotFailOverWhenPrivacyBlocksOrWhenThereAreNoNewCards() = runBlocking {
        val never = fake(AiProviderKind.GEMINI, thread, done)
        val blocked = HomeCompose.generate(listOf(fake(AiProviderKind.OPENAI, AiDelta.Error(AiErrorKind.BLOCKED, null, "[Test] blocked")), never), request) {}
        assertTrue(blocked is HomeCompose.Result.Failed && blocked.blocked)
        val empty = AiDelta.Text("""{"skills":[],"memories":[],"collections":[],"context":""}""")
        assertTrue(HomeCompose.generate(listOf(fake(AiProviderKind.OPENAI, empty, done), never), request) {} is HomeCompose.Result.NoChanges)
    }

    @Test fun geminiModelsComeFromTheNativeListEveryPageGenerateContentOnly() {
        val pages = mapOf(
            null to (200 to """{"models":[{"name":"models/gemini-test-flash","supportedGenerationMethods":["generateContent","countTokens"]},{"name":"models/text-embedding-test","supportedGenerationMethods":["embedContent"]}],"nextPageToken":"p2"}"""),
            "p2" to (200 to """{"models":[{"name":"models/gemini-test-pro","supportedGenerationMethods":["generateContent"]}]}""")
        )
        assertEquals(listOf("gemini-test-flash", "gemini-test-pro"), GeminiClient.discoverGeminiModels("test-key-not-real") { pages.getValue(it) })
    }

    @Test fun geminiDiscoveryShowsGooglesErrorText() {
        val e = assertThrows(IllegalStateException::class.java) {
            GeminiClient.discoverGeminiModels("test-key-not-real") { 400 to """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT"}}""" }
        }
        assertEquals("Model list failed (HTTP 400): API key not valid. Please pass a valid API key.", e.message)
    }

    @Test fun homePreflightDoesNotRequireTheGeminiDestination() = runBlocking<Unit> {
        val sources = setOf(CloudSource.CALENDAR)
        val gate = CloudRequestGate({ CloudConsent(enabled = true, sources = sources, providers = setOf(AiProviderKind.OPENROUTER)) })
        gate.requireSources(sources)
        assertEquals("test-openai", gate.textRequest(sources, AiProviderKind.OPENROUTER) { "test-openai" })
        assertThrows(CloudRequestBlocked::class.java) { gate.request(sources, AiProviderKind.GEMINI) { error("network should not be reached") } }
    }
}
