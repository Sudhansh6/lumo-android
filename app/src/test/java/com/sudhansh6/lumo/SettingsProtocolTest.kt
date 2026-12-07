package com.sudhansh6.lumo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsProtocolTest {
    @Test fun legacyReasoningSettingsKeepSolButDefaultNewAskAndAutomaticToLunaLow() {
        val legacy = Json.decodeFromString(AiSettings.serializer(), """{"openRouterKey":"[Test] key","openRouterModel":"openai/gpt-6.2-sol"}""")
        assertEquals("openai/gpt-6-luna", AiRouter.ask(legacy)?.model)
        assertEquals("openai/gpt-6-luna", AiRouter.automaticRoute(legacy)?.model)
        assertEquals(ThinkingLevel.LOW, AiRouter.automaticRoute(legacy)?.thinking)
        assertEquals("openai/gpt-6.2-sol", AiRouter.authoring(legacy)?.model)
        val custom = legacy.copy(openRouterAskModel = "[Test] chosen", openRouterAskThinking = ThinkingLevel.MEDIUM)
        val restored = Json.decodeFromString(AiSettings.serializer(), Json.encodeToString(AiSettings.serializer(), custom))
        assertEquals(custom, restored)
    }

    @Test fun modelIdsParseOpenAiGeminiAndOllamaDataShape() {
        val fixtures = listOf(
            """{"data":[{"id":"gpt-a"},{"id":"gpt-b"}]}""" to listOf("gpt-a", "gpt-b"),
            """{"data":[{"id":"gemini-a"}]}""" to listOf("gemini-a"),
            """{"data":[{"id":"llama3"},{"id":"qwen"}]}""" to listOf("llama3", "qwen")
        )
        fixtures.forEach { (body, expected) -> assertEquals(expected, ModelCatalog.parseIds(body)) }
    }

    @Test fun decisionsParseTheRecordedNoulChoiceAndOrderedScoreShapes() {
        val response = OpenRouterStream.decisions("""{"answers":{
            "needs_action":{"type":"noul","noul":0.95},
            "kind":{"choice":"important_mail","probabilities":{"important_mail":1.0},"confidence":1},
            "urgency":{"score":1.01,"legend":{"0":"[Test] Low","1":"[Test] Medium","2":"[Test] High"},"probabilities":{"0":0.1,"1":0.79,"2":0.11},"confidence":0.99}
        },"usage":{"prompt_tokens":424,"cost":0.000018}}""")
        val answers = response.getValue("answers").jsonObject
        assertEquals(0.95, answers.getValue("needs_action").jsonObject.getValue("noul").jsonPrimitive.double, 0.0)
        assertEquals("important_mail", answers.getValue("kind").jsonObject.getValue("choice").jsonPrimitive.content)
        val score = answers.getValue("urgency").jsonObject
        assertEquals(1.01, score.getValue("score").jsonPrimitive.double, 0.0)
        assertEquals(0.99, score.getValue("confidence").jsonPrimitive.double, 0.0)
        assertEquals("[Test] Medium", score.getValue("legend").jsonObject.getValue("1").jsonPrimitive.content)
        assertEquals("typesafe/jev-1.14", AiSettings().openRouterDecisionsModel)
    }

    @Test fun providerPresetUrlsAreExact() {
        assertEquals("https://api.openai.com/v1", ProviderPresets.baseUrl("OpenAI"))
        assertEquals("https://openrouter.ai/api/v1", ProviderPresets.baseUrl("OpenRouter"))
        assertEquals("https://generativelanguage.googleapis.com/v1beta/openai", ProviderPresets.baseUrl("Gemini"))
        assertEquals("https://api.groq.com/openai/v1", ProviderPresets.baseUrl("Groq"))
    }
}
