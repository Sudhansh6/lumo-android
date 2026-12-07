package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

class FocusAskTest {
    private val focus = Focus("lanterns", "[Test] Lantern workshop", 0)
    private val model = FocusModel(focus, items = listOf(
        FocusItem("todo", FocusKind.TODO, "Cut paper", source = "own"),
        FocusItem("done", FocusKind.TODO, "Buy glue", source = "own", done = true),
        FocusItem("note", FocusKind.NOTE, "Blue lantern instructions", "Fold the paper into four equal parts", "notes")
    ), maybe = listOf(FocusItem("irrelevant", FocusKind.NOTE, "Blue paint newsletter")))



    @Test fun recipeRepairDoesNotRequireGeminiAndDoesRequireTheSeparateGrant() {
        val provider = AiProviderKind.OPENAI
        val ready = CloudConsent(true, setOf(CloudSource.WEB_RECIPES), setOf(provider))
        assertNull(RecipeAuthor.gate(ready, provider, true))
        assertNotNull(RecipeAuthor.gate(ready, provider, false))
        assertNotNull(RecipeAuthor.gate(ready.copy(sources = setOf(CloudSource.ASK)), provider, true))
        assertNotNull(RecipeAuthor.gate(ready, AiProviderKind.GEMINI, true))
    }
}
