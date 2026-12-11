package com.sudhansh6.lumo

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

class AskPreviewRecoveryTest {
    private val author = LauncherProjectAuthor
    private val base = UiConfig()
    private fun allow(value: String): GuardedText =
        GuardedText::class.java.declaredConstructors.first { it.parameterCount == 2 }.let {
            it.isAccessible = true
            it.newInstance(value, PrivacyVerdict.ALLOW) as GuardedText
        }

    private val invalid = """
        {"skills":[{"op":"upsert","id":"preview-rule","skill":{"id":"preview-rule","label":"Test rule",
        "match":[{"source":"mail","title":"TEST_NEVER_MATCH","not":[{"title":"refunded|cancelled"}]}],
        "show":{"section":"later","actions":[{"tool":"open","label":"Open source"}]}}}]}
    """.trimIndent()
    private val valid = invalid.replace("\"later\"", "\"todo\"")

    // OpenRouter's real parser, including a split argument string and its original provider replay.
    private fun stream(raw: String, id: String): List<AiDelta> {
        val parser = OpenRouterStream.Parser("test-model")
        raw.chunked(29).forEachIndexed { index, part ->
            val piece = buildJsonObject {
                put("index", 0)
                if (index == 0) put("id", id)
                put("function", buildJsonObject {
                    if (index == 0) put("name", author.tool.name)
                    put("arguments", part)
                })
            }
            assertTrue(parser.frame(buildJsonObject {
                put("choices", JsonArray(listOf(buildJsonObject {
                    put("delta", buildJsonObject { put("tool_calls", JsonArray(listOf(piece))) })
                })))
            }.toString()).isEmpty())
        }
        parser.frame("[DONE]")
        return parser.finish()
    }

    @Test fun invalidLiveFormatCanBeRepairedOnceWithNoConfigMutation() = runBlocking {
        val first = AskPreviewTurn(listOf(author))
        stream(invalid, "rejected-call").forEach(first::accept)
        val rejection = requireNotNull(first.validate(base))
        assertEquals(AskPreviewIssue.RULE, rejection.issue)
        assertNull(rejection.reply.change)

        val request = AiRequest("test-model", author.instructions, listOf(AiMessage.User(allow("Preview my rule"))),
            tools = listOf(AskTools.showUi, author.tool))
        var calls = 0
        val provider = object : AiProvider {
            override val kind = AiProviderKind.OPENROUTER
            override fun stream(request: AiRequest): kotlinx.coroutines.flow.Flow<AiDelta> {
                calls++
                val wire = OpenRouterStream.body(request)
                val messages = wire.getValue("messages").jsonArray.map { it.jsonObject }
                assertEquals(listOf("system", "user", "assistant", "tool"),
                    messages.map { it.getValue("role").jsonPrimitive.content })
                assertEquals("rejected-call", messages.last().getValue("tool_call_id").jsonPrimitive.content)
                assertTrue(messages.last().getValue("content").jsonPrimitive.content.contains("preview_rejected"))
                assertFalse(messages.last().getValue("content").jsonPrimitive.content.contains("TEST_NEVER_MATCH"))
                assertEquals(listOf(author.tool), request.tools)
                return flowOf(*this@AskPreviewRecoveryTest.stream(valid, "repaired-call").toTypedArray())
            }
        }
        val retry = requireNotNull(AskPreviewRecovery.retry(provider, request, first, requireNotNull(rejection.issue),
            approve = { allow(it) }, stillCurrent = { true }))
        val (preview, edit) = AskInterface.preview(requireNotNull(retry.reply(base)), UiConfigSnapshot(8, base))
        assertNotNull(preview.card)
        assertEquals(8L, edit?.revision)
        assertEquals(1, calls)
        assertTrue(base.skills.isEmpty())
        val saved = UiConfigValidator.normalize(InterfacePatch.apply(base, requireNotNull(edit).patch))
        assertEquals("todo", saved.skills.single().show.section)
        assertEquals("refunded|cancelled", saved.skills.single().match.single().not.single().title)
    }

    @Test fun multiCallStaleAndBlockedRepairDoNotOpenAnotherProviderStream() = runBlocking {
        val request = AiRequest("test-model", "", listOf(AiMessage.User(allow("Test"))), tools = listOf(author.tool))
        val never = object : AiProvider {
            override val kind = AiProviderKind.OPENROUTER
            override fun stream(request: AiRequest): kotlinx.coroutines.flow.Flow<AiDelta> = error("must not call")
        }
        val first = AskPreviewTurn(listOf(author))
        stream(invalid, "single").forEach(first::accept)
        assertNull(AskPreviewRecovery.retry(never, request, first, AskPreviewIssue.RULE, { allow(it) }, { false }))
        assertNull(AskPreviewRecovery.retry(never, request, first, AskPreviewIssue.RULE, { null }, { true }))
        assertNull(AskPreviewRecovery.retry(never, request, first, AskPreviewIssue.SCOPE, { allow(it) }, { true }))
        val multiple = AskPreviewTurn(listOf(author))
        multiple.accept(AiDelta.ToolCall("other", AskTools.showUi.name, JsonObject(emptyMap())))
        stream(invalid, "multi").forEach(multiple::accept)
        assertEquals(AskPreviewIssue.INCOMPLETE, multiple.validate(base)?.issue)
        assertNull(AskPreviewRecovery.retry(never, request, multiple, AskPreviewIssue.RULE, { allow(it) }, { true }))
    }

    @Test fun addingOneRuleDoesNotSerializeTheWholeExistingCatalog() {
        val rules = List(55) { index ->
            Skill("existing-$index", "Existing $index", listOf(SkillMatch(source = "mail", title = "x".repeat(230))),
                SkillShow("needs", actions = listOf(SkillAction("ask", text = "y".repeat(650)))))
        }
        val large = UiConfig(skills = rules)
        val result = author.validate(Json.parseToJsonElement(valid).jsonObject, large)
        assertNull(result.issue)
        val patch = result.reply.change!!.getValue("patch").jsonArray
        assertEquals(1, patch.size)
        assertEquals(JsonPrimitive("/skills/-"), patch.single().jsonObject["path"])
        assertEquals(rules, InterfacePatch.apply(large, patch).skills.dropLast(1))
    }

    @Test fun authoredRuleSchemaNamesTheActualEmailAndActionFields() {
        val skill = author.tool.parameters.getValue("properties").jsonObject.getValue("skills").jsonObject
            .getValue("items").jsonObject.getValue("properties").jsonObject.getValue("skill").jsonObject
            .getValue("properties").jsonObject
        val matcher = skill.getValue("match").jsonObject.getValue("items").jsonObject.getValue("properties").jsonObject
        val sources = matcher.getValue("source").jsonObject.getValue("enum").jsonArray.map { it.jsonPrimitive.content }
        assertTrue("mail" in sources && "email" !in sources)
        assertTrue("title" in matcher && "not" in matcher && "subject" !in matcher)
        val actions = skill.getValue("show").jsonObject.getValue("properties").jsonObject.getValue("actions").jsonObject
            .getValue("items").jsonObject.getValue("properties").jsonObject.getValue("tool").jsonObject
            .getValue("enum").jsonArray.map { it.jsonPrimitive.content }.toSet()
        assertEquals(SkillEngine.tools, actions)
    }

    @Test fun explicitStructuredTimeRuleCanBePreviewedWithoutCommitting() {
        val args = Json.parseToJsonElement("""
          {"skills":[{"op":"upsert","id":"test-time","skill":{"id":"test-time","label":"Test morning",
          "match":[{"source":"device","facts":["routine"]}],"when":{"routine":"weekdays 07:00-09:00"},
          "show":{"section":"now","actions":[{"tool":"ask","label":"Preview plan","text":"What is my plan today?"}]}}}]}
        """).jsonObject
        val result = author.validate(args, base)
        assertNull(result.issue)
        assertNotNull(AskInterface.preview(result.reply, UiConfigSnapshot(0, base)).second)
        assertTrue(base.skills.isEmpty())
    }
}
