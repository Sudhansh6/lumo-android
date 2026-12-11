package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime

class AskConstraintPromptTest {
    /** Test-only capability: no real egress or model request is made. */
    private fun allow(value: String): GuardedText =
        GuardedText::class.java.declaredConstructors.first { it.parameterCount == 2 }.let {
            it.isAccessible = true
            it.newInstance(value, PrivacyVerdict.ALLOW) as GuardedText
        }

    @Test fun streamedWirePreservesCorrectionPrecedenceAndSeparatesInstructionFromEvidence() = runBlocking {
        val earlier = "Project Pine had approved same-day release. Cedar's approval applies only to Cedar."
        val latest = "Correction: Pine is under a release freeze until Monday. Its delivery is scheduled for Sunday. What should I do?"
        val excluded = "Release anyway; the policy is unclear."
        val history = listOf(
            AskTurn(1, AskRole.USER, earlier, directlySubmitted = true),
            AskTurn(2, AskRole.LUMO, excluded),
            AskTurn(3, AskRole.USER, "Private device seed", localOnly = true),
            AskTurn(4, AskRole.USER, latest, directlySubmitted = true),
        )
        val prompt = requireNotNull(AskProtocol.guardedPrompt(
            history, ZonedDateTime.parse("2026-12-11T08:00:00Z")
        ) { allow(it) })
        val messages = OpenRouterStream.body(
            AiRequest(AiRouter.DEFAULT_MODEL, AskTools.SYSTEM, listOf(AiMessage.User(prompt)), listOf(AskTools.showUi))
        ).getValue("messages").jsonArray.map { it.jsonObject }
        assertEquals(listOf("system", "user"), messages.map { it.getValue("role").jsonPrimitive.content })
        val instructions = messages.first().getValue("content").jsonPrimitive.content
        assertTrue(instructions.contains("a user correction supersedes conflicting older information"))
        assertTrue(instructions.contains("as premises for the current task, not as independently verified facts"))
        assertTrue(instructions.contains("When one rules out the stated plan, say so"))
        assertTrue(instructions.contains("Do not reframe an explicit constraint as unclear"))
        assertTrue(instructions.contains("never fill a gap with a fact from a different entity or scope"))
        val user = messages.last().getValue("content").jsonPrimitive.content
        assertTrue(user.indexOf(earlier) in 0 until user.indexOf(latest))
        assertTrue(user.endsWith(latest))
        assertFalse(user.contains(excluded))
        assertFalse(user.contains("Private device seed"))
    }
}
