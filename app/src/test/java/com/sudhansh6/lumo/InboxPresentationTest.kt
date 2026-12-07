package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InboxPresentationTest {
    private val now = 1_000_000L
    private val ordinary = LumoNotificationItem("a", "test.app", "Test app", "Update", "", now, false)
    private val held = ordinary.copy(key = "q", title = "[Test] Held update", importance = 2)
    private val ready = PhoneInboxSource.READY
    private val skills = listOf(Skill("test-update", "[Test] Update", listOf(SkillMatch()), SkillShow("updates")))
    private fun build(items: List<LumoNotificationItem>, now: Long, rules: InboxRules = InboxRules(), modes: Map<String, UiNotificationMode> = emptyMap()) =
        InboxModel.build(items, now, rules, modes = modes, skills = skills)
    private fun page(source: PhoneInboxSource, vararg items: LumoNotificationItem) =
        InboxFrame(source, build(items.toList(), now)).page()

    @Test fun startupAndFailedReadsNeverAttestToAnEmptyPhone() {
        assertEquals(InboxPage.LOADING, InboxFrame().page())
        assertEquals(PhoneInboxSource.ACCESS_OFF, PhoneInboxSource.afterRead(false, false))
        assertEquals(PhoneInboxSource.ACCESS_OFF, PhoneInboxSource.afterRead(false, true))
        assertEquals(PhoneInboxSource.UNAVAILABLE, PhoneInboxSource.afterRead(null, false))
        assertEquals(PhoneInboxSource.UNAVAILABLE, PhoneInboxSource.afterRead(true, false))
        assertEquals(InboxPage.ACCESS_OFF, page(PhoneInboxSource.ACCESS_OFF))
        assertEquals(InboxPage.UNAVAILABLE, page(PhoneInboxSource.UNAVAILABLE))
        assertEquals(InboxPage.EMPTY, page(PhoneInboxSource.afterRead(true, true)))
    }

    @Test fun heldOnlyHasRealRowsAndCanTransitionThroughEmptyAndBack() {
        val model = build(listOf(held, held.copy(key = "q2", text = "[Test] Separate update")), now)
        assertEquals(1, model.held.size)
        assertEquals(2, model.heldCount)
        assertEquals(InboxPage.HELD_ONLY, InboxFrame(ready, model).page())
        assertEquals(InboxPage.EMPTY, page(ready)) // last row hidden during Undo
        assertEquals(InboxPage.HELD_ONLY, page(ready, held))
        assertEquals(InboxPage.GROUPED, page(ready, ordinary, held))
        assertEquals(listOf(InboxSection.DIGEST, InboxSection.HELD), InboxModel.sentence(build(listOf(ordinary, held), now)).map { it.target })
    }

    @Test fun neverShowRemainsHiddenAndQuietRemainsHeld() {
        fun taught(action: TeachAction) = InboxFrame(ready, build(listOf(ordinary), now,
            InboxRules().with(TeachRule(action, ordinary.packageName, ordinary.app)))).page()
        assertEquals(InboxPage.EMPTY, taught(TeachAction.NEVER_APP))
        assertEquals(InboxPage.HELD_ONLY, taught(TeachAction.QUIET_APP))
    }

    @Test fun webFallbackIsNotAnEmptyOrFullyConnectedPhone() {
        val web = ordinary.copy(key = "web:w-${"a".repeat(24)}:c:${"b".repeat(24)}", packageName = "web.whatsapp.com",
            incomingWhatsAppPreview = true, category = "msg", sender = "Example")
        assertTrue(WebMessages.verifiedIncoming(web))
        for (source in listOf(PhoneInboxSource.UNAVAILABLE, PhoneInboxSource.ACCESS_OFF)) {
            assertEquals(InboxPage.WEB_ONLY, page(source, web))
            assertEquals(InboxPage.WEB_ONLY, page(source, web.copy(importance = 2)))
            val muted = build(listOf(web), now, modes = mapOf(web.packageName to UiNotificationMode.MUTE))
            assertTrue(muted.isEmpty)
            // Muting one site never hides another app's notifications.
            assertFalse(build(listOf(web, ordinary), now, modes = mapOf(web.packageName to UiNotificationMode.MUTE)).isEmpty)
            assertFalse(InboxFrame(source, muted).page() == InboxPage.EMPTY)
        }
    }


}
