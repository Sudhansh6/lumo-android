package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

class RecentNotificationThreadTest {
    private val item = LumoNotificationItem("notification-1", "com.test.chat", "Test Chat", "Test Team",
        "Can you review?", 20_000L, true, category = "msg", sender = "Test Rae",
        conversation = "Test Team", sourceMessageAt = 19_000L)
    private val anchor = turn(item.text, item.sourceMessageAt!!)
    private fun turn(text: String, at: Long, attachment: Boolean = false) =
        RecentNotificationThread.Posted(text, item.sender, at, attachment)

    @Test fun onlyPrecedingMessagesAreShownInChronologicalOrderAndOverlapDoesNotDuplicate() {
        val posted = (1..7).map { turn("Posted item $it", it * 1000L) }
        val result = RecentNotificationThread.preceding(item, item, posted.drop(2) + anchor,
            posted.take(6) + anchor, canRead = true)
        assertEquals(posted.takeLast(5).map { it.body }, result?.preceding?.map { it.body })
        assertEquals(List(5) { item.sender }, result?.preceding?.map { it.author })
    }

    @Test fun staleOrDeniedContextNeverReturnsAnyEarlierText() {
        val posted = listOf(turn("Earlier actual context", 1L), anchor)
        listOf(item.copy(key = "replacement"), item.copy(packageName = "com.test.other"), item.copy(text = "Actually no"),
            item.copy(postTime = 25_000L), item.copy(sourceMessageAt = 18_000L), item.copy(secret = true),
            item.copy(incomingWhatsAppPreview = true)).forEach { replacement ->
            assertNull(RecentNotificationThread.preceding(item, replacement, posted, emptyList(), canRead = true))
        }
        assertNull(RecentNotificationThread.preceding(item, item, posted, emptyList(), canRead = false))
        assertNull(RecentNotificationThread.preceding(item, item, listOf(posted.first()), emptyList(), canRead = true))
        assertNull(RecentNotificationThread.preceding(item, item, posted.dropLast(1) + anchor.copy(attachment = true),
            emptyList(), canRead = true))
    }

    @Test fun unsupportedAndSensitiveTurnsAreNotRenderedAndNothingIsInvented() {
        val safe = turn("Actual safe context", 7_000L)
        val privateRows = listOf(turn("Sensitive attachment caption", 12_000L, true),
            turn("The verification code is 448889", 13_000L), turn("Write to hidden@example.test", 14_000L),
            turn("Unproven time", 0L), turn("Future context", 22_000L),
            turn("Hidden bidi \u202esequence", 15_000L))
        val historicAtAnchor = turn("Unproven time tie", anchor.at)
        assertEquals(listOf(safe.body), RecentNotificationThread.preceding(item, item, privateRows + safe + anchor,
            listOf(historicAtAnchor), canRead = true)?.preceding?.map { it.body })
        assertNull(RecentNotificationThread.preceding(item, item, privateRows + anchor, emptyList(), canRead = true))
    }

    @Test fun identicalRealTurnsWithinOnePostedArrayAreNotInventedOrCollapsed() {
        val earlier = turn("Same text", 12_000L)
        assertEquals(2, RecentNotificationThread.preceding(item, item, listOf(earlier, earlier, anchor),
            listOf(earlier), canRead = true)?.preceding?.size)
    }
}
