package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZonedDateTime

/** Canned model tool calls go through the actual streaming reducer and revision-checked config store. */
class AskAuthoredHomeDemoTest {
    @get:Rule val files = TemporaryFolder()
    private val now = ZonedDateTime.parse("2030-01-22T09:00:00-08:00")
    private val at = now.toInstant().toEpochMilli()
    private val focus = Focus("fixture-trip", "Pine trip", at - 4_000_000L)
    private val model = FocusModel(focus, items = listOf(
        FocusItem("synthetic-flight", FocusKind.FLIGHT, "Flight ZZ 120", source = "calendar", departure = at + 3_600_000L, end = at + 14_400_000L),
        FocusItem("synthetic-stay", FocusKind.STAY, "Harbor Lodge"),
    ))

    private fun toolReply(author: AskPreview, args: JsonObject, base: UiConfig): AskProtocol.Reply {
        val stream = AskPreviewTurn(listOf(author))
        stream.accept(AiDelta.ToolCall("synthetic-tool-call", author.tool.name, args))
        // Before the model stream has completed, the tool must not present an Apply button.
        assertNull(stream.reply(base)?.change)
        stream.accept(AiDelta.Done("test-model", AiUsage(), JsonArray(emptyList())))
        return requireNotNull(stream.reply(base))
    }

    private fun rule(id: String, hours: Int) = buildJsonObject {
        put("skills", """{"skills":[{"op":"upsert","id":"$id","skill":{"id":"$id","label":"Flight reminder","match":[{"source":"focus","facts":["kind.flight"]}],"when":{"anchor":"start","before":${hours * 3600},"after":0},"show":{"section":"now","title":"Review flight booking","actions":[{"tool":"open","label":"Open booking"}]}}}]}""")
    }

    private suspend fun apply(store: UiConfigStore, offer: AskProtocol.Reply): Long {
        val base = store.load()
        val (preview, edit) = AskInterface.preview(offer, base)
        assertNotNull(preview.card)
        assertNotNull(edit)
        assertEquals(base, store.load())
        val tools = InterfaceTools(store) { ActionDisposition.AUTO }
        tools.execute(InterfaceTools.GET, JsonObject(emptyMap()))
        return requireNotNull(tools.execute(InterfaceTools.CHANGE, requireNotNull(offer.change)).change).revision
    }

    private fun render(skills: List<Skill>, atTime: ZonedDateTime = now, scope: Focus = focus) =
        HomeRenderer.render(atTime, HomeFloor.compose(emptyList(), skills, atTime, collectionId = scope.id,
            collectionTitle = scope.title, focusEvidence = FocusSkillEvidence.items(model.copy(focus = scope))))

    @Test fun askCreatesPreviewsRevisesAndUndoesARuleWithoutRebuild() = runBlocking {
        val store = UiConfigStore(files.root)
        val author = LauncherProjectAuthor.scoped(focus.id)
        val initial = store.load()
        val first = toolReply(author, rule("flight-reminder", 3), initial.config)
        val patch = first.change!!.getValue("patch") as JsonArray
        val candidate = UiConfigValidator.normalize(InterfacePatch.apply(initial.config, patch))
        assertTrue(RuleReplay.focus(initial.config.skills, candidate.skills, model, now, emptyMap())
            .any { it.title == "Review flight booking" && it.source.contains("Would appear") })
        assertFalse(render(initial.config.skills).contains("Review flight booking"))
        apply(store, first)
        val original = UiConfigStore(files.root).load().config.skills
        assertTrue(render(original).contains("Review flight booking"))
        assertFalse(render(original, scope = focus.copy(id = "other-trip")).contains("Review flight booking"))
        assertFalse(HomeRenderer.render(now, HomeFloor.compose(emptyList(), original, now,
            focusEvidence = FocusSkillEvidence.items(model))).contains("Review flight booking"))

        // Feedback: change only the window of the named rule, preserving its match and action.
        val revised = toolReply(author, buildJsonObject {
            put("ruleUpdate", """{"rule":"Flight reminder","changes":{"when":{"before":0}}}""")
        }, store.load().config)
        val revision = apply(store, revised)
        val after = UiConfigStore(files.root).load().config.skills
        assertEquals(listOf("flight-reminder"), after.map { it.id })
        assertEquals(original.single().match, after.single().match)
        assertEquals(original.single().show.actions, after.single().show.actions)
        assertEquals("start", after.single().window?.anchor)
        assertFalse(render(after).contains("Review flight booking"))
        assertTrue(render(after, now.plusHours(1)).contains("Review flight booking"))
        assertNotNull(store.undo(revision))
        assertTrue(render(store.load().config.skills).contains("Review flight booking"))
        val output = java.io.File("build/ask-rule-replay").apply { mkdirs() }
        listOf(render(initial.config.skills), render(original), render(after), render(after, now.plusHours(1)),
            render(store.load().config.skills)).forEachIndexed { index, html ->
            java.io.File(output, "$index.html").writeText(html)
        }
    }

    @Test fun askCanProposeNamedAppShortcutThroughItsRealTool() = runBlocking {
        val store = UiConfigStore(files.root)
        val args = buildJsonObject {
            put("pins", """[{"op":"add","path":"/pinnedShortcuts/-","value":{"id":"bike-to-work","label":"Bike to work","package":"me.lyft.android"}}]""")
        }
        val offer = toolReply(LauncherProjectAuthor, args, store.load().config)
        apply(store, offer)
        assertEquals("Bike to work", store.load().config.pinnedShortcuts.single().label)
        val disallowed = buildJsonObject { put("pins", """[{"op":"replace","path":"/focusAutoCollect","value":false}]""") }
        assertNull(toolReply(LauncherProjectAuthor, disallowed, store.load().config).change)
        assertNull(toolReply(LauncherProjectAuthor.scoped(focus.id), args, store.load().config).change)
    }

    @Test fun askCanAuthorAReturnCardUsingExistingMailEvidence() = runBlocking {
        val store = UiConfigStore(files.root)
        val source = """{"skills":[{"op":"upsert","id":"returns-to-review","skill":{"id":"returns-to-review","label":"Returns to review","match":[{"source":"mail","title":"return authorized","not":[{"title":"cancelled|refunded"}]}],"show":{"section":"todo","title":"Return to drop off","detail":"{text}","actions":[{"tool":"open","label":"Open return source"}]}}}]}"""
        val offer = toolReply(LauncherProjectAuthor, buildJsonObject { put("skills", source) }, store.load().config)
        val records = listOf(
            Item("synthetic-return", "mail", title = "Return authorized", text = "Drop off at Pine Parcel by January 25.", at = at),
            Item("synthetic-receipt", "mail", title = "Return authorized and refunded", at = at),
        )
        fun renderReturn() = HomeRenderer.render(now, HomeFloor.compose(records, store.state.value.config.skills, now))
        assertFalse(renderReturn().contains("Open return source"))
        apply(store, offer)
        assertTrue(renderReturn().contains("Open return source"))
        assertTrue(renderReturn().contains("Pine Parcel"))
        assertEquals(listOf("synthetic-return"), HomeFloor.compose(records, store.state.value.config.skills, now).skills.map { it.item.id })
    }

    @Test fun endRelativeRuleUsesTheRecordTimestampNotItsExpiration() {
        val rule = Skill("after", "Evidence after event", listOf(SkillMatch(source = "focus")),
            SkillShow("now"), window = SkillWhen(before = 0, after = 200, anchor = "end"), into = focus.id)
        val after = now.plusHours(4).plusSeconds(1)
        assertTrue(render(listOf(rule), after).contains("Flight ZZ 120"))
        val stay = FocusSkillEvidence.items(model).single { it.id.endsWith("synthetic-stay") }
        assertTrue(SkillEngine.evaluate(listOf(stay), listOf(rule), after.toInstant().toEpochMilli(), now.zone).isEmpty())
    }
}
