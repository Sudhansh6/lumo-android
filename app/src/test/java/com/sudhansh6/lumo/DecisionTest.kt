package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DecisionTest {
    private val now = 1_800_000_000_000L
    private val item = Item("[Test] mail", "mail", title = "[Test] Review request", text = "[Test] Please review", at = now)
    private val question = Question("noul", "[Test] Does this need a reply?")
    private fun skill(id: String) = Skill(id, "[Test] $id", listOf(SkillMatch(source = "mail")), SkillShow("needs"),
        window = SkillWhen(answers = mapOf("reply" to Threshold(gte = .8))), ask = mapOf("reply" to question))

    @Test fun recordedEnvelopeParsesEveryTypedAnswerAndIgnoresUsage() {
        val parsed = Decision.parse(Json.parseToJsonElement("""{"answers":{"a":{"noul":0.97},"b":{"choice":"important_mail","confidence":0.93},"c":{"score":2,"confidence":0.9}},"usage":{"cost":0.0001}}""").jsonObject)
        assertEquals(.97, parsed.getValue("a").confidence, .0001)
        assertTrue(parsed.getValue("b").passes(Threshold(eq = "important_mail")))
        assertTrue(parsed.getValue("c").passes(Threshold(gte = 2.0)))
        assertFalse(parsed.getValue("c").passes(Threshold(gte = 3.0)))
        assertTrue(runCatching { Decision.parse(Json.parseToJsonElement("""{"answers":{"a":{"noul":1.4}}}""").jsonObject) }.isFailure)
    }
    @Test fun everyCandidateQuestionIsBatchedOnceAndDuplicateQuestionsShareAnAnswer() = runBlocking {
        var calls = 0
        val skills = listOf(skill("first"), skill("second"))
        val decision = SkillEngine.decide(item, skills, now) { questions ->
            calls++; assertEquals(1, questions.size)
            questions.mapValues { Answer(noul = .98, confidence = .98) }
        }
        assertEquals(1, calls)
        assertEquals(2, SkillEngine.evaluate(listOf(item), skills, now, decisions = mapOf(item.id to decision)).size)
        assertEquals(decision, SkillEngine.decide(item, skills, now, decision) { calls++; error("[Test] unexpected call") })
        assertEquals(1, calls)
    }
    @Test fun revisionOrQuestionChangeInvalidatesOnlyMissingAnswers() = runBlocking {
        val first = skill("first")
        val cached = SkillEngine.decide(item, listOf(first), now) { it.mapValues { Answer(noul = .99, confidence = .99) } }
        val changed = first.copy(ask = mapOf("reply" to question.copy(instructions = "[Test] A different question")))
        var calls = 0
        SkillEngine.decide(item, listOf(first, changed.copy(id = "changed")), now, cached) { calls++; assertEquals(1, it.size); it.mapValues { Answer(noul = .99, confidence = .99) } }
        assertEquals(1, calls)
        SkillEngine.decide(item.copy(text = "[Test] Revised body"), listOf(first), now, cached) { calls++; it.mapValues { Answer(noul = .99, confidence = .99) } }
        assertEquals(2, calls)
    }
    @Test fun unavailableAbstainsWhileDeterministicSkillsStillWorkAndLowConfidenceEscalates() = runBlocking {
        val rule = skill("first")
        val offline = SkillEngine.decide(item, listOf(rule), now) { null }
        assertTrue(offline.answers.isEmpty()); assertTrue(offline.escalations.isEmpty())
        val plain = rule.copy(id = "plain", ask = emptyMap(), window = null)
        assertEquals(listOf("plain"), SkillEngine.evaluate(listOf(item), listOf(rule, plain), now, decisions = mapOf(item.id to offline)).map { it.skill.id })
        val uncertain = SkillEngine.decide(item, listOf(rule), now) { it.mapValues { Answer(noul = .55, confidence = .55) } }
        assertEquals(setOf("first"), uncertain.escalations)
        assertTrue(SkillEngine.evaluate(listOf(item), listOf(rule), now, decisions = mapOf(item.id to uncertain)).isEmpty())
    }
    @Test fun typedAnswersMustMatchTheirQuestionSchema() = runBlocking {
        assertTrue(runCatching { SkillEngine.decide(item, listOf(skill("first")), now) { it.mapValues { Answer(choice = "[Test] wrong type", confidence = .99) } } }.isFailure)
        val score = Question("score", "[Test] Urgency", JsonArray(listOf(JsonPrimitive("none"), JsonPrimitive("urgent"))))
        assertFalse(score.accepts(Answer(score = 2.0, confidence = .99)))
    }
    @Test fun stableCatalogAndContextPrecedeVolatileTimeHistoryAndLatestQuestion() {
        val prefix = "SKILLS (data):\n" + SkillEngine.catalog(skillFixtures()) + "\nCONTEXT: [Test] Trip"
        val prompt = AskProtocol.cloudConversation("[Test] Time", listOf("[Test] Earlier"), "[Test] Latest", 64000, prefix)!!
        assertTrue(prompt.startsWith(prefix))
        assertTrue(prompt.indexOf("Now:") < prompt.indexOf("[Test] Earlier"))
        assertTrue(prompt.endsWith("[Test] Latest"))
        assertEquals(SkillEngine.catalog(skillFixtures()), SkillEngine.catalog(skillFixtures().reversed()))
    }

    @Test fun expiredOrDisabledCandidatesNeverSpendAModelCallOrKeepAnEscalation() = runBlocking {
        val rule = skill("test-expiry")
        val uncertain = SkillEngine.decide(item, listOf(rule), now) { it.mapValues { Answer(noul = .55, confidence = .55) } }
        val expired = rule.copy(until = now)
        val output = SkillEngine.decide(item, listOf(expired), now, uncertain) { error("[Test] Expired rule must not call") }
        assertTrue(output.escalations.isEmpty())
        assertTrue(SkillEngine.decide(item, listOf(rule.copy(enabled = false)), now) { error("[Test] Disabled rule must not call") }.answers.isEmpty())
    }


    @Test fun noulQuestionsOmitCriteriaOnTheWire() {
        val wire = SkillEngine.json.encodeToJsonElement(Question.serializer(), Question("noul", "[Test] Is this a role outreach?")).jsonObject
        assertFalse("criteria" in wire)
        assertEquals("noul", wire["type"]?.jsonPrimitive?.content)
    }
}
