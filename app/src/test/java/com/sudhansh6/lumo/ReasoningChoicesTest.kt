package com.sudhansh6.lumo

import com.sudhansh6.lumo.ThinkingLevel.HIGH
import com.sudhansh6.lumo.ThinkingLevel.LOW
import com.sudhansh6.lumo.ThinkingLevel.MEDIUM
import com.sudhansh6.lumo.ThinkingLevel.MINIMAL
import com.sudhansh6.lumo.ThinkingLevel.NONE
import com.sudhansh6.lumo.ThinkingLevel.XHIGH
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReasoningChoicesTest {
    private fun openAi(model: String) = ReasoningChoices.forModel(AiProviderKind.OPENAI, model)
    private fun gemini(model: String) = ReasoningChoices.forModel(AiProviderKind.GEMINI, model)

    @Test fun openAiOffersWhatEachFamilyTakes() {
        assertEquals(listOf(LOW, MEDIUM, HIGH), openAi("o4-mini"))
        assertEquals(listOf(MINIMAL, LOW, MEDIUM, HIGH), openAi("gpt-5-mini"))
        assertEquals(listOf(HIGH), openAi("gpt-5-pro"))
        assertEquals(listOf(NONE, LOW, MEDIUM, HIGH), openAi("gpt-5.1"))
        assertEquals(listOf(NONE, LOW, MEDIUM, HIGH, XHIGH), openAi("gpt-5.1-codex-max"))
        assertEquals(listOf(NONE, LOW, MEDIUM, HIGH, XHIGH), openAi("gpt-5.2"))
        assertEquals(listOf(MEDIUM, HIGH, XHIGH), openAi("gpt-5.2-pro"))
        assertEquals(listOf(NONE, LOW, MEDIUM, HIGH, XHIGH), openAi("gpt-6"))
        assertTrue(openAi("gpt-4.1").isEmpty())
        assertEquals(listOf(LOW, MEDIUM, HIGH), openAi("some-new-model"))
    }

    @Test fun geminiOffersLevelsOrBudgets() {
        assertEquals(listOf(LOW, MEDIUM, HIGH), gemini("gemini-2.5-pro"))
        assertEquals(listOf(NONE, LOW, MEDIUM, HIGH), gemini("models/gemini-2.5-flash"))
        assertEquals(listOf(MINIMAL, LOW, MEDIUM, HIGH), gemini("gemini-3-flash-preview"))
        assertEquals(listOf(LOW, HIGH), gemini("gemini-3-pro-preview"))
        assertEquals("Dynamic", ReasoningChoices.label(AiProviderKind.GEMINI, "gemini-2.5-flash", HIGH))
        assertEquals("Off", ReasoningChoices.label(AiProviderKind.GEMINI, "gemini-2.5-flash", NONE))
        assertEquals("Medium \u00b7 8k tokens", ReasoningChoices.label(AiProviderKind.GEMINI, "gemini-2.5-flash", MEDIUM))
        assertEquals("Extra high", ReasoningChoices.label(AiProviderKind.OPENAI, "gpt-5.2", XHIGH))
    }

    @Test fun anUnsupportedLevelMovesToTheNearestSupportedOne() {
        assertEquals(LOW, ReasoningChoices.coerce(listOf(LOW, HIGH), MINIMAL))
        assertEquals(LOW, ReasoningChoices.coerce(listOf(LOW, HIGH), MEDIUM)) // tie goes lower
        assertEquals(HIGH, ReasoningChoices.coerce(listOf(LOW, HIGH), XHIGH))
        assertEquals(XHIGH, ReasoningChoices.coerce(emptyList(), XHIGH))
    }

    @Test fun pickingAModelKeepsOrCoercesItsEffort() {
        val start = AiSettings(openAiModel = "gpt-5.2", openAiThinking = XHIGH)
        val picked = AiProviderTabs.pickModel(AiProviderTabs.openAi, start, "o3")
        assertEquals("o3", picked.openAiModel)
        assertEquals(HIGH, picked.openAiThinking)
        assertEquals(XHIGH, AiProviderTabs.pickModel(AiProviderTabs.openAi, start, "gpt-6").openAiThinking)
    }

    @Test fun geminiRequestsCarryTheNewLevels() {
        assertEquals(0, GeminiStream.thinkingConfig("gemini-2.5-flash", NONE)["thinkingBudget"]!!.jsonPrimitive.int)
        assertEquals(24576, GeminiStream.thinkingConfig("gemini-2.5-pro", XHIGH)["thinkingBudget"]!!.jsonPrimitive.int)
        assertEquals("minimal", GeminiStream.thinkingConfig("gemini-3-flash", MINIMAL)["thinkingLevel"]!!.jsonPrimitive.content)
        assertEquals("high", GeminiStream.thinkingConfig("gemini-3-pro", XHIGH)["thinkingLevel"]!!.jsonPrimitive.content)
    }
}
