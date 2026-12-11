package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class AskProtocolTest {
    @Test fun promptKeepsTheUserInAgentAndNamesMissingEvidence() = assertTrue(AskTools.SYSTEM.contains("already in Agent") && !AskTools.SYSTEM.contains("in unlocked Agent") && AskTools.SYSTEM.contains("connect Mail or Calendar in Sources"))

    @Test
    fun parsesTextAndCard() {
        val reply = AskProtocol.parse("""{"text":"Two flights tomorrow.","card":{"header":"Tomorrow","rows":[{"title":"AI 504","source":"BLR 09:40","uri":"https://example.com/b"}]}}""")
        assertEquals("Two flights tomorrow.", reply.text)
        assertEquals(AskCard("Tomorrow", listOf(ReadingItem("AI 504", "BLR 09:40", "https://example.com/b"))), reply.card)
    }

    @Test
    fun toleratesFencesAndPlainText() {
        assertEquals("Hi", AskProtocol.parse("```json\n{\"text\":\"Hi\",\"card\":null}\n```").text)
        assertEquals("Just text", AskProtocol.parse("Just text").text)
        assertNull(AskProtocol.parse("""{"text":"x","card":"<div>legacy html</div>"}""").card)
    }

    @Test
    fun dropsEmptyRowsAndUnsafeLinks() {
        assertNull(AskProtocol.parse("""{"text":"x","card":{"rows":[{"title":"  "}]}}""").card)
        val card = AskProtocol.parse("""{"text":"x","card":{"rows":[{"title":"Pay","uri":"javascript:alert(1)"}]}}""").card
        assertEquals("", card?.rows?.single()?.uri)
    }

    @Test
    fun rendererEscapesCardThroughHomeRows() {
        val html = HomeRenderer.card(AskCard("Today", listOf(ReadingItem("<b>Gym</b>", "6 pm", "https://example.com"))))
        assertTrue(html.contains("<h2 class=\"section-header\">Today</h2>"))
        assertTrue(html.contains("&lt;b&gt;Gym&lt;/b&gt;"))
        assertTrue(html.contains("data-uri=\"https://example.com\""))
    }

    @Test
    fun stripsMarkdownFromText() {
        assertEquals("Leave at 9", AskProtocol.parse("""{"text":"## **Leave** at 9"}""").text)
    }

    @Test
    fun promptKeepsOnlyFinishedTurnsInOrder() {
        val history = listOf(
            AskTurn(1, AskRole.USER, "When is my flight?"),
            AskTurn(2, AskRole.LUMO, "", state = AskTurnState.FAILED),
            AskTurn(3, AskRole.USER, "And the hotel?")
        )
        val prompt = AskProtocol.prompt(history, ZonedDateTime.of(2026, 11, 19, 9, 41, 0, 0, ZoneId.of("Asia/Kolkata")))
        assertTrue(prompt.startsWith("Now: Thursday 19 November 2026, 09:41"))
        assertTrue(prompt.indexOf("User: When is my flight?") < prompt.indexOf("User: And the hotel?"))
        assertFalse(prompt.contains("Lumo: "))
    }

    @Test
    fun cardHeightGrowsWithRows() {
        val one = AskCard(rows = listOf(ReadingItem("A")))
        val three = AskCard("Header", List(3) { ReadingItem("A", "detail") })
        assertTrue(AskProtocol.cardHeightDp(three) > AskProtocol.cardHeightDp(one))
    }




}
