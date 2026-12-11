package com.sudhansh6.lumo

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** R9: each phone-tool step keeps what it found, so a tap can show it. */
class AskStepsTest {
    private val request = buildJsonObject { put("id", "search"); put("args", buildJsonObject { put("query", JsonPrimitive("grand canyon")) }) }

    @Test fun aStepShowsItsLineAndWhatTheReadFound() {
        val long = "You: what do I have for this trip Lumo: For your Grand Canyon trip, I found a stay at Canyon Lodge near the South Rim"
        val result = AskTurn(1, AskRole.LUMO, "Found 1 local result.", card = AskCard("On this phone", listOf(ReadingItem("Trip", long))))
        val step = AskSteps.step(request, result)
        assertEquals("Search · “grand canyon” · 1 result", step.label)
        assertEquals("Found 1 local result.", step.detail.first())
        assertTrue(step.detail[1].length <= 121 && step.detail[1].endsWith("…") && !step.detail[1].endsWith(" …"))
    }

    @Test fun aStepNamesEveryValueItWasCalledWith() {
        val flights = buildJsonObject { put("id", "flights"); put("args", buildJsonObject { put("from", "SFO"); put("to", "LAS"); put("date", "2026-12-20") }) }
        assertEquals("Flights · “SFO · LAS · 2026-12-20” · nothing found", AskSteps.label(flights, null))
    }

    /** R35: a read with its own live card (flights) is shown, not "nothing found". */
    @Test fun aReadWithItsOwnCardIsShown() {
        val request = buildJsonObject { put("id", "flights"); put("args", buildJsonObject { put("from", "SFO"); put("to", "LAS"); put("date", "2026-12-20") }) }
        assertEquals("Flights · “SFO · LAS · 2026-12-20” · shown", AskSteps.label(request, AskTurn(0, AskRole.LUMO, "", ui = "root = Stack([])")))
    }

    @Test fun aNativeCueStaysTerminalButSearchEvidenceDoesNot() {
        val cue = MomentAction.Intent("Directions", MomentIntentKind.DIRECTIONS, MomentPrefill("Test destination"))
        val directions = AskTurn(0, AskRole.LUMO, "Directions", cue = cue)
        val results = AskTurn(0, AskRole.LUMO, "Found one", card = AskCard("Result", listOf(ReadingItem("Test"))))
        assertTrue(AskSteps.hasActionableSurface(directions))
        assertTrue(AskSteps.hasActionableSurface(directions.copy(cue = null, ui = "root = Stack([])")))
        assertEquals(false, AskSteps.hasActionableSurface(results))
        assertEquals(false, AskSteps.hasActionableSurface(null))
    }

    @Test fun aStepWithNothingFoundHasNothingToOpen() {
        val step = AskSteps.step(request, null)
        assertEquals("Search · “grand canyon” · nothing found", step.label)
        assertTrue(step.detail.isEmpty())
    }
}
