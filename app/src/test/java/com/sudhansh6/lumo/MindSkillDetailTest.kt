package com.sudhansh6.lumo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MindSkillDetailTest {
    @Test fun bundledSkillShowsActualMatchClassifierAndCardRules() {
        val source = SkillFiles.read(null, "skill.json").first { it.first == "orders" }.second
        val sections = MindSkillDetail.home(SkillEngine.decode(source)).associate { it.heading to it.lines.joinToString(" ") }
        assertTrue(sections.getValue("Matches").contains("Source: Email"))
        assertTrue(sections.getValue("Matches").contains("ongoing"))
        assertTrue(sections.getValue("Classifier questions").contains("What is this personal item?"))
        assertTrue(sections.getValue("What it shows").contains("Only on the item’s local day."))
    }

    @Test fun activeAuthoredRoutineShowsRealPromptRatherThanOnlyAnOnSwitch() {
        val authored = Skill("test-routine", "[Test] Evening", listOf(SkillMatch(source = "note", title = "Read")),
            SkillShow("none"), run = SkillRun("[Test] Summarize the evening notes.", "daily 20:00"), origin = "[Test] Agent")
        val sections = MindSkillDetail.home(authored).associate { it.heading to it.lines }
        assertTrue("Schedule: daily 20:00" in sections.getValue("Routine"))
        assertTrue(authored.run!!.prompt in sections.getValue("Routine"))
        assertTrue(sections.getValue("Matches").single().contains("Title pattern: Read"))
    }

    @Test fun readerShowsDeclaredStepsButNeverExtractRequestOrSecretValues() {
        val recipe = Recipe("https://example.test/path?secret=private", "custom", listOf("city"),
            listOf(RecipeStep.Load("/search?test=private"), RecipeStep.Wait("#private"),
                RecipeStep.Fetch("GET", "/api?secret=private", mapOf("Authorization" to "private-token"), "private-request", "items")),
            "return 'private-output';", "v1")
        val detail = MindSkillDetail.reader(recipe).single().lines.joinToString(" ")
        assertTrue(detail.contains("Inputs: city"))
        assertTrue(detail.contains("Read a same-site endpoint (GET)"))
        assertTrue(detail.contains("Extract structured fields"))
        assertFalse(detail.contains("private"))
    }
}
