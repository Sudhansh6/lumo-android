package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

/** Synthetic live-source provenance. No classifier, notification archive or real conversation. */
class WhatsAppRankingTest {
    private val now = 90_000_000L
    private val host = "web.whatsapp.com"
    private val preview = LumoNotificationItem(
        key = "web:${WebSourceIds.forUrl("https://$host/")}:${WebLists.thread("[Test] Club")}",
        packageName = host, app = "[Test] WhatsApp", title = "[Test] Club", text = "[Test] Could you review the plan?",
        postTime = now - 10, canReply = false, canOpen = true, category = "msg", hasPeople = true,
        sender = "[Test] Kim", conversation = "[Test] Club", incomingWhatsAppPreview = true)
    private fun rank(item: LumoNotificationItem, rules: InboxRules = InboxRules(), mode: UiNotificationMode = UiNotificationMode.NORMAL) =
        InboxModel.kind(item, now, rules, webMode = mode, skills = skillFixtures())
    @Test fun liveIncomingMessageUsesTheSameDeterministicReplySkill() {
        assertEquals(InboxKind.NEEDS, rank(preview))
        val inbox = InboxModel.build(listOf(preview), now, skills = skillFixtures())
        assertEquals(preview.key, inbox.needs.single().latest.key)
        assertEquals("[Test] Club", inbox.needs.single().name)
        assertEquals(NotificationSignal.NORMAL, NotificationSignals.of(preview))
        assertTrue("reply" in ContextBuilder.notification(preview).facts)
    }
    @Test fun sourceAndTeachControlsOutrankSkills() {
        assertEquals(InboxKind.HIDDEN, rank(preview, InboxRules().with(TeachRule(TeachAction.NEVER_APP, host, "[Test] WhatsApp"))))
        assertEquals(InboxKind.HELD, rank(preview, InboxRules().with(TeachRule(TeachAction.QUIET_APP, host, "[Test] WhatsApp"))))
        assertEquals(InboxKind.HIDDEN, rank(preview, mode = UiNotificationMode.MUTE))
        assertEquals(InboxKind.HELD, rank(preview, mode = UiNotificationMode.QUIET))
        assertEquals(InboxKind.DIGEST, rank(preview, mode = UiNotificationMode.DIGEST))
        assertEquals(InboxKind.HIDDEN, rank(preview.copy(postTime = now - 86400001)))
    }
    @Test fun malformedOrSensitiveWebProjectionsStayHidden() {
        val invalid = listOf(preview.copy(incomingWhatsAppPreview = false), preview.copy(packageName = "com.whatsapp"),
            preview.copy(key = "web:not-a-thread"), preview.copy(key = "not-a-web-key"), preview.copy(secret = true),
            preview.copy(ongoing = true), preview.copy(debugTest = true), preview.copy(text = "[Test] Your verification code is 123456"))
        invalid.forEach { assertEquals(it.key, InboxKind.HIDDEN, rank(it)) }
    }
    @Test fun orphanedRawWebsiteCacheIsNotAnActiveNotificationSource() {
        val raw = WebContextItem("[Test] former-source", "c:abc", "[Test] Club", "[Test] Request", now - 1, 4, "https://$host/")
        assertTrue(WebMessages.feed(listOf(raw), WebSiteProfile(host, kind = "messages"), now, emptyMap(), "test.chat").isEmpty())
    }
}
