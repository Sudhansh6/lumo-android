package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveModelTest {
    @Test
    fun transcriptionDeltasAccumulateIntoOneExchange() {
        val live = LiveConversation()
        live.input("When is")
        live.input(" my flight")
        live.output("Tomorrow at")
        live.output(" 06:10.")
        assertEquals(listOf(LiveExchange("When is my flight", "Tomorrow at 06:10.")), live.visible)
    }

    @Test
    fun cumulativeChunksReplaceRatherThanRepeat() {
        val live = LiveConversation()
        live.input("When is")
        live.input("When is my flight")
        assertEquals("When is my flight", live.currentUser)
    }

    @Test
    fun onlyTheLastTwoExchangesStayVisible() {
        val live = LiveConversation()
        listOf("one", "two", "three").forEach { word ->
            live.input(word)
            live.output("re $word")
            live.turnComplete()
        }
        assertEquals(listOf("two", "three"), live.visible.map { it.user })
    }

    @Test
    fun talkingOverTheReplyStartsANewExchange() {
        val live = LiveConversation()
        live.input("Book a cab")
        live.output("For what time")
        live.input("Actually, never mind")
        assertEquals(2, live.visible.size)
        assertEquals("Actually, never mind", live.currentUser)
        assertEquals("", live.visible.last().model)
    }

    @Test
    fun turnCompleteStartsFreshAndClearDropsEverything() {
        val live = LiveConversation()
        live.input("Hi")
        live.turnComplete()
        live.input("Again")
        assertEquals(listOf("Hi", "Again"), live.visible.map { it.user })
        live.clear()
        assertTrue(live.visible.isEmpty())
    }

    @Test
    fun tailKeepsTheNewestWordsAtAWordBoundary() {
        val text = "alpha beta gamma delta epsilon zeta eta theta"
        val tail = liveTail(text, 20)
        assertTrue(tail.startsWith("\u2026"))
        assertTrue(text.endsWith(tail.removePrefix("\u2026")))
        assertTrue(tail.length <= 21)
        assertEquals("short", liveTail("  short ", 20))
    }

    @Test
    fun levelIsZeroForSilenceAndRisesWithLoudness() {
        fun tone(amplitude: Int) = ByteArray(3_200) { index -> val sample = if ((index / 2) % 2 == 0) amplitude else -amplitude; if (index % 2 == 0) (sample and 0xff).toByte() else (sample shr 8).toByte() }
        assertEquals(0f, pcmLevel(ByteArray(3_200)))
        val quiet = pcmLevel(tone(300))
        val loud = pcmLevel(tone(12_000))
        assertTrue(quiet > 0f && quiet < loud)
        assertTrue(loud <= 1f)
        assertEquals(12_000.0, pcmRms(tone(12_000)), 1.0)
        assertEquals(0.0, pcmRms(ByteArray(1)), 0.0)
    }

    @Test
    fun cardStackIsNewestFirstDeduplicatedAndCapped() {
        val a = LiveCard(LiveCardKind.TICKET, "BLR to GOI")
        val b = LiveCard(LiveCardKind.DAY, "Check-in")
        val c = LiveCard(LiveCardKind.ITEM, "Hotel email")
        val d = LiveCard(LiveCardKind.ITEM, "Cab")
        val stacked = LiveCards.stack(listOf(a, b), listOf(c, a.copy(detail = "updated"), d))
        assertEquals(listOf("Hotel email", "BLR to GOI", "Cab"), stacked.map { it.title })
        assertEquals("updated", stacked[1].detail)
    }


}
