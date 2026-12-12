package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

class NativeNoticeIngressTest {
    private val row = LumoNotificationItem("one", "com.example.chat", "Example Chat", "Practice sender",
        "Practice message", 10_000, true, sourceMessageAt = 9_000)

    @Test fun deviceStatusRedrawsWithoutAdmittingHomeWork() {
        val ingress = NativeNoticeIngress()
        val status = row.copy(category = "status", ongoing = true)
        assertFalse(ingress.posted(status))
        assertFalse(ingress.removed(status.key, status))
        assertTrue(HomeRefresh.affectsFloor(NativeNoticeIngress.DISPLAY_CHANGED))
        assertNull(LauncherWake.from(NativeNoticeIngress.DISPLAY_CHANGED))
        assertEquals(LauncherWake.SOURCE, LauncherWake.from("notification.feed.changed"))
        assertEquals(LauncherWake.SOURCE, LauncherWake.from("notification.removed"))
    }

    @Test fun revisedOrWithdrawnEvidenceWakesButExactRepostsDoNot() {
        val ingress = NativeNoticeIngress()
        assertTrue(ingress.posted(row))
        assertFalse(ingress.posted(row.copy(postTime = 11_000)))
        assertTrue(ingress.posted(row.copy(text = "New wording")))
        assertTrue(ingress.posted(row.copy(outgoingMessage = true)))
        assertTrue(ingress.posted(row.copy(sourceMessageAt = 9_500)))
        assertTrue(ingress.removed(row.key, row))
        assertTrue(ingress.posted(row))
        ingress.clear()
        assertTrue(ingress.posted(row))
    }

    @Test fun noSourceTimestampDoesNotConflateRepeatedNewNotifications() {
        val ingress = NativeNoticeIngress()
        val notice = row.copy(sourceMessageAt = null)
        assertTrue(ingress.posted(notice))
        assertTrue(ingress.posted(notice.copy(postTime = 11_000)))
        assertTrue(ingress.posted(null))
        val timer = notice.copy(category = "alarm", ongoing = true)
        assertTrue(ingress.posted(timer))
        assertTrue(ingress.posted(timer.copy(whenMillis = 400)))
    }
}
