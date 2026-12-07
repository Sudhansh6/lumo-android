package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** SPEC NOTIF-2/3/4: Lumo pops up only what its triage says needs you, once per post. */
class BannerPolicyTest {
    @Test fun callsAlarmsAndFullScreenIntentsKeepTheirOwnScreen() {
        assertEquals(NativeBannerKind.CALL, BannerPolicy.nativeKind(false, android.app.Notification.CATEGORY_CALL))
        assertEquals(NativeBannerKind.ALARM, BannerPolicy.nativeKind(false, android.app.Notification.CATEGORY_ALARM))
        assertEquals(NativeBannerKind.FULL_SCREEN, BannerPolicy.nativeKind(true, null))
        assertEquals(NativeBannerKind.ORDINARY, BannerPolicy.nativeKind(false, android.app.Notification.CATEGORY_MESSAGE))
        assertEquals(NativeBannerKind.ORDINARY, BannerPolicy.nativeKind(false, null))
    }

    private val now = 1_800_000_000_000L

    private fun item(
        key: String,
        pkg: String,
        title: String,
        text: String = "",
        category: String? = null,
        sender: String? = null,
        importance: Int = 4,
        ongoing: Boolean = false,
        at: Long = now - 1_000L
    ) = LumoNotificationItem(
        key = key, packageName = pkg, app = pkg.substringAfterLast('.'), title = title, text = text, postTime = at,
        canReply = false, category = category, sender = sender, importance = importance, ongoing = ongoing
    )

    private fun pops(i: LumoNotificationItem, rules: InboxRules = InboxRules(), testData: Boolean = false) =
        BannerPolicy.interrupts(i, now, rules, testData, skills = skillFixtures())

    @Test
    fun peopleCallsRemindersAndCodesPopUp() {
        assertTrue(pops(item("wa", "com.whatsapp", "Asha", "Are we on for 7?", category = "msg", sender = "Asha")))
        assertTrue(pops(item("mc", "com.samsung.android.dialer", "Missed call", "Ravi", category = "missed_call")))
        assertFalse(pops(item("cal", "com.google.android.calendar", "Dentist", "in 15 minutes", category = "reminder")))
        assertTrue(pops(item("otp", "com.hdfc", "HDFC Bank", "482913 is your OTP for login. Do not share it.")))
    }

    @Test
    fun noRawPopUpsForEverythingElse() {
        // A newsletter with a sender Person, a promo, a plain app update, an ongoing ride, an old code.
        assertFalse(pops(item("gm", "com.google.android.gm", "1440 Daily Digest", "Trump-Xi summit", category = "email", sender = "1440")))
        assertFalse(pops(item("promo", "com.myntra.android", "Flat 60% off", category = "promo")))
        assertFalse(pops(item("li", "com.linkedin.android", "5 new jobs for you")))
        assertFalse(pops(item("uber", "com.ubercab", "Your driver is 4 min away", ongoing = true)))
        assertFalse(pops(item("old", "com.hdfc", "HDFC Bank", "482913 is your OTP", at = now - 11 * 60_000L)))
    }

    @Test
    fun theUsersWordWins() {
        val asha = item("wa", "com.whatsapp", "Asha", "Are we on for 7?", category = "msg", sender = "Asha")
        // Android channel muted (LOW) by the user, or taught Quiet / Never.
        assertFalse(pops(asha.copy(importance = 2)))
        assertFalse(pops(asha, InboxRules(listOf(TeachRule(TeachAction.QUIET_APP, "com.whatsapp", "WhatsApp")))))
        assertFalse(pops(asha, InboxRules(listOf(TeachRule(TeachAction.NEVER_APP, "com.whatsapp", "WhatsApp")))))
    }

    @Test
    fun testDataPopsUpOnlyWhileShown() {
        val test = item("t", TestData.SHELL_PACKAGE, "[Test] Asha", "Are we on?", sender = "Asha [Test]")
        val real = item("wa", "com.whatsapp", "Asha", "Are we on for 7?", category = "msg", sender = "Asha")
        assertTrue(pops(test, testData = true))
        assertFalse(pops(test, testData = false))
        assertFalse(pops(real, testData = true))
    }

    @Test
    fun onePopUpPerPost() {
        val memory = BannerMemory()
        val first = item("wa", "com.whatsapp", "Asha", "Are we on for 7?")
        assertTrue(memory.fresh(first, alertOnce = false))
        // Same key and words re-posted (a re-sync): no second banner.
        assertFalse(memory.fresh(first, alertOnce = false))
        // A new message on the same key pops up, unless the app said "alert once".
        assertFalse(memory.fresh(first.copy(text = "Running late"), alertOnce = true))
        assertTrue(memory.fresh(first.copy(text = "See you there"), alertOnce = false))
        // Removed, then posted again: it's new.
        memory.forget("wa")
        assertTrue(memory.fresh(first, alertOnce = false))
    }
}
