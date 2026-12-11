package com.sudhansh6.lumo

import java.time.ZonedDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test

/** No package manager, installed app, location grant, provider, door, or physical action. */
class NativeHandoffHeroTest {
    private val at = ZonedDateTime.parse("2031-02-04T20:30:00-08:00")
    private val homeEvidence = Item("synthetic-crossing-1", "device", at = at.toInstant().toEpochMilli(),
        facts = setOf("fixture-arrived-home"))
    private val app = "com.example.fixtureentry"
    private val launcher = "com.example.fixturelauncher"
    private val approvedRoute = "https://entry.example.test/show-panel"

    private fun request(tool: String, label: String, uri: String) = Json.parseToJsonElement("""
        {"skills":[{"op":"upsert","id":"fixture-open-entry","skill":{
          "id":"fixture-open-entry","label":"Fixture entry","match":[{"source":"device","facts":["fixture-arrived-home"]}],
          "when":{"anchor":"at","before":0,"after":120},
          "show":{"section":"needs","max_age":120,"actions":[{"tool":"$tool","label":"$label","target":"$app","uri":"$uri"}]}
        }}]}
    """) as JsonObject

    private fun proposal(label: String, uri: String): List<Skill> {
        val initial = UiConfig()
        val author = LauncherProjectAuthor
        val turn = AskPreviewTurn(listOf(author))
        turn.accept(AiDelta.ToolCall("fixture-tool", author.tool.name, request("open", label, uri)))
        assertNull(turn.reply(initial)?.change)
        turn.accept(AiDelta.Done("fixture-no-model", AiUsage(), JsonArray(emptyList())))
        val patch = requireNotNull(turn.reply(initial)?.change?.get("patch")) as JsonArray
        assertTrue(HomeFloor.compose(listOf(homeEvidence), initial.skills, at).skills.isEmpty())
        return UiConfigValidator.normalize(InterfacePatch.apply(initial, patch)).skills
    }

    @Test fun approvedScreenAppearsOnlyAfterTheInjectedHomeCrossingAndNeverExecutes() {
        val skills = proposal("Open entry screen", approvedRoute)
        val unavailable = HomeFloor.compose(listOf(homeEvidence), skills, at, installed = { false })
        assertTrue(unavailable.skills.isEmpty())
        val sameCountryTravel = ContextBuilder.arrival("US", "San Francisco", at.toInstant().toEpochMilli())
        assertTrue(HomeFloor.compose(listOf(sameCountryTravel), skills, at).skills.isEmpty())
        assertTrue(HomeFloor.compose(listOf(homeEvidence), skills, at.minusSeconds(1)).skills.isEmpty())
        assertTrue(HomeFloor.compose(listOf(homeEvidence), skills, at.plusSeconds(121)).skills.isEmpty())
        val visible = HomeFloor.compose(listOf(homeEvidence), skills, at, installed = { it == app })
        val action = visible.skills.single().skill.show.actions.single()
        assertEquals(SkillAction("open", label = "Open entry screen", target = app, uri = approvedRoute), action)
        assertTrue(LauncherCueActions.allowed(action, launcher))
        assertFalse(LauncherCueActions.allowed(action.copy(tool = "unlock"), launcher))
    }

    @Test fun anUnsupportedExactRouteHasASeparatelyAuthoredHonestAppFallback() {
        val invalid = LauncherProjectAuthor.reply(request("open", "Open entry screen", "intent://unlock"), UiConfig())
        val unlock = LauncherProjectAuthor.reply(request("unlock", "Unlock entry", ""), UiConfig())
        assertNull(invalid.change)
        assertNull(unlock.change)
        val local = HomeFloor.compose(listOf(homeEvidence), proposal("Open entry app", ""), at)
        val action = local.skills.single().skill.show.actions.single()
        assertEquals("Open entry app", action.label)
        assertEquals("", action.uri)
        assertTrue(LauncherCueActions.allowed(action, launcher))
        assertFalse(LauncherCueActions.allowed(action.copy(target = "$app/.PrivateActivity"), launcher))
    }
}
