package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** NotificationSignals (H's Home floor and app cues) and the shared age labels; the Inbox has LumoInboxModelTest. */
class NotificationCenterGroupingTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val today: LocalDate = LocalDate.of(2026, 11, 19)
    private val noon = today.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val hour = 3_600_000L

    private fun item(
        key: String,
        pkg: String,
        at: Long,
        ongoing: Boolean = false,
        title: String = key,
        text: String = "",
        category: String? = null,
        importance: Int = LumoNotificationItem.IMPORTANCE_UNKNOWN,
        hasPeople: Boolean = false,
        systemApp: Boolean = false
    ) = LumoNotificationItem(
        key = key, packageName = pkg, app = pkg.substringAfterLast('.'), title = title, text = text, postTime = at, canReply = false,
        ongoing = ongoing, category = category, importance = importance, hasPeople = hasPeople, systemApp = systemApp
    )

    @Test
    fun signalsUseAndroidCategoriesAndTheUsersMuting() {
        assertEquals(NotificationSignal.LIVE, NotificationSignals.of(item("call", "com.dialer", noon, ongoing = true, category = "call")))
        assertEquals(NotificationSignal.SYSTEM, NotificationSignals.of(item("sync", "com.mail", noon, ongoing = true)))
        // The user muted this chat's channel: quiet, even though it carries people.
        assertEquals(NotificationSignal.SYSTEM, NotificationSignals.of(item("group", "com.chat", noon, hasPeople = true, importance = 2)))
        // Raw sign-in words do not bypass the user's muted channel.
        assertEquals(NotificationSignal.SYSTEM, NotificationSignals.of(item("login", "com.app", noon, title = "New sign-in to your account", importance = 2)))
        assertEquals(NotificationSignal.NORMAL, NotificationSignals.of(item("mail", "com.mail", noon, category = "email", title = "Weekly digest")))
    }

    @Test
    fun notificationTextSaysEachLineOnce() {
        // Q24: Gmail's big text repeats the subject as the body's first line.
        val subject = "Amazon Price Alert for WH-1000XM6"
        assertEquals("$subject Amazon found a lower price", NotificationText.clean("Amazon", "$subject\n$subject Amazon found a lower price"))
        assertEquals(subject, NotificationText.clean("Amazon", "$subject\n$subject"))
        assertEquals(subject, NotificationText.clean("Amazon", "$subject\nAmazon Price Alert for WH-1000…"))
        // A title echoed as the first line goes; distinct lines and single lines are untouched.
        assertEquals("See you at 7", NotificationText.clean("Asha", "Asha\nSee you at 7"))
        assertEquals("Line one\nLine two", NotificationText.clean("T", "Line one\nLine two"))
        assertEquals("Asha", NotificationText.clean("Asha", "Asha"))
    }

    @Test
    fun relativeTimeLabels() {
        assertEquals("now", NotificationGrouping.relativeTime(noon - 20_000L, noon, zone))
        assertEquals("5m ago", NotificationGrouping.relativeTime(noon - 5 * 60_000L, noon, zone))
        assertEquals("3h ago", NotificationGrouping.relativeTime(noon - 3 * hour, noon, zone))
        assertEquals("Yesterday", NotificationGrouping.relativeTime(noon - 20 * hour, noon, zone))
        assertEquals("Nov 16", NotificationGrouping.relativeTime(noon - 72 * hour, noon, zone))
    }

    @Test
    fun `a bare email address title reads as its brand`() {
        assertEquals("Amazon", NotificationText.sender("return@amazon.com"))
        assertEquals("Uber", NotificationText.sender("<noreply@email.uber.com>"))
        assertEquals("Monzo", NotificationText.sender("help@monzo.co.uk"))
        assertEquals("Asha Rao", NotificationText.sender("Asha Rao"))
        assertEquals("Asha <asha@x.com>", NotificationText.sender("Asha <asha@x.com>"))
    }
}
