package com.sudhansh6.lumo

import java.io.File
import org.junit.Assert.*
import org.junit.Test

internal fun skillFixtures(): List<Skill> = File("src/main/assets/skills").listFiles()!!.sortedBy { it.name }.map { SkillEngine.decode(it.readText()) }
internal fun decisionFixture(item: Item, kind: String = "other", action: Boolean = false, trip: Boolean = false, stage: String = "",
                             skills: List<Skill> = skillFixtures()): Decision {
    val answers = skills.flatMap { it.ask.values }.associate { question ->
        val answer = when (question.type) {
            "choice" -> {
                val keys = (question.criteria as kotlinx.serialization.json.JsonObject).keys
                Answer(choice = if (kind in keys) kind else if (stage in keys) stage else if (action && "important_mail" in keys) "important_mail" else keys.last(), confidence = .99)
            }
            "score" -> Answer(score = if (action) 2.0 else 0.0, confidence = .99)
            else -> Answer(noul = if (question.instructions.contains("personal action") && action || question.instructions.contains("definite date") && trip) .99 else .01, confidence = .99)
        }
        SkillEngine.questionKey(question) to answer
    }
    return Decision(SkillEngine.revision(item), answers)
}

class SkillEngineTest {
    private val now = 1_800_000_000_000L
    private fun item(id: String = "[Test] item") = Item(id, "notification", "test.messages", "[Test] Sender", "[Test] Question", "[Test] Body", now)
    private fun skill() = Skill("test", "[Test] Rule", listOf(SkillMatch(source = "notification", from = "Sender", not = listOf(SkillMatch(facts = setOf("muted"))))), SkillShow("needs", actions = listOf(SkillAction("open"))))

    @Test fun allBuiltinsUseTheSameStrictFormat() {
        val skills = skillFixtures()
        assertTrue(skills.size >= 16)
        assertEquals(skills.size, skills.distinctBy { it.id }.size)
        assertTrue(skills.any { it.id == "trip-prep" && it.ask.isNotEmpty() })
        skills.forEach { assertEquals(it, SkillEngine.decode(SkillEngine.json.encodeToString(Skill.serializer(), it))) }
    }
    @Test fun orClausesAndFieldsNegationAndExpiryAreLocal() {
        val rule = skill().copy(match = skill().match + SkillMatch(source = "mail"), until = now + 10)
        assertEquals(1, SkillEngine.evaluate(listOf(item()), listOf(rule), now).size)
        assertEquals(0, SkillEngine.evaluate(listOf(item().copy(facts = setOf("muted"))), listOf(rule), now).size)
        assertEquals(0, SkillEngine.evaluate(listOf(item()), listOf(rule), now + 10).size)
        assertEquals(1, SkillEngine.evaluate(listOf(item().copy(source = "mail")), listOf(rule), now).size)
    }
    @Test fun groupingRetainsAllMembersAndCollectionAssignment() {
        val hits = SkillEngine.evaluate(listOf(item("[Test] a"), item("[Test] b")), listOf(skill().copy(group = "sender", into = "[Test] Collection")), now)
        assertEquals(1, hits.size); assertEquals(2, hits.single().items.size)
        assertEquals("[Test] Collection", hits.single().skill.into)
    }
    @Test fun rulesCannotBecomeCodeOrArbitraryIntents() {
        assertTrue(runCatching { SkillEngine.validate(skill().copy(show = SkillShow("needs", actions = listOf(SkillAction("execute"))))) }.isFailure)
        assertFalse(SkillEngine.safeAppUri("javascript:alert(1)"))
        assertFalse(SkillEngine.safeAppUri("intent://unsafe"))
        assertTrue(SkillEngine.safeAppUri("spotify:collection:tracks"))
        assertTrue(runCatching { SkillEngine.decode("{\"id\":\"test\",\"code\":\"[Test] invalid\"}") }.isFailure)
    }
    @Test fun attentionIdentityNeverRetainsSenderOrNotificationContent() {
        val hit = SkillEngine.evaluate(listOf(item()), listOf(skill()), now).single()
        assertFalse(hit.attentionKey.contains("Sender")); assertFalse(hit.attentionKey.contains("Question"))
    }
}
