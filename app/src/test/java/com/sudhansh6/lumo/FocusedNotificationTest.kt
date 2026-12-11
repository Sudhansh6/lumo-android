package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

/** Real projection, synthetic inputs. No Android notifications, clipboard, account or network. */
class FocusedNotificationTest {
    private val url = "https://web.whatsapp.com/"
    private val now = 90_000L
    private val source = WebSource(WebSourceIds.forUrl(url), url, lastSyncAt = now, state = WebSourceState.SYNCED)
    private val row = WebContextItem(source.id, WebLists.thread("Team"), "Team", "Ari: Thanks!", now, 1, url,
        PreviewDirection.INCOMING, "Ari", ChatListScope.ACTIVE, sourceMessageAt = now)
    private fun live(row: WebContextItem = this.row, hidden: Map<String, WebMessages.Hide> = emptyMap()) =
        WebMessages.feed(listOf(row), WebSiteProfile(host = "web.whatsapp.com", kind = "messages"), now, hidden, "lumo").singleOrNull()
    private val item = live()!!
    private val expected = NotificationTap.revision(item)
    private fun select(current: LumoNotificationItem?, config: UiConfig = UiConfig(), rules: InboxRules = InboxRules()) =
        NotificationTap.selected(current, expected, config, rules, now)

    @Test fun tapModeChoosesPreviewOrSourceButNeitherModeTurnsAnExplicitReplyIntoAnOpen() {
        assertEquals(NotificationTap.Destination.PREVIEW, NotificationTap.destination(item, UiConfig().notificationDetailMode, false))
        assertEquals(NotificationTap.Destination.SOURCE, NotificationTap.destination(item, NotificationDetailMode.SOURCE, false))
        NotificationDetailMode.entries.forEach { assertEquals(NotificationTap.Destination.EDIT_REPLY, NotificationTap.destination(item, it, true)) }
    }

    @Test fun detailIsBoundToTheDisplayedSenderSourceTimeAndTextEvenAtTheSameTimestamp() {
        assertEquals(item, select(item))
        assertEquals("Team", item.conversation); assertEquals("Ari", item.sender); assertEquals("Thanks!", item.text)
        listOf(item.copy(sender = "A"), item.copy(conversation = "Other"), item.copy(title = "Another chat"),
            item.copy(text = "New preview"), item.copy(postTime = now - 1), item.copy(packageName = "other"),
            item.copy(incomingWhatsAppPreview = false)).forEach { assertNull(select(it)) }
        val decorated = item.copy(classification = NotificationClassification(NotificationMeaningKind.PERSON, .9f))
        assertEquals(decorated, select(decorated))
        assertEquals(item.key to expected, NotificationTap.cardTarget(NotificationTap.cardId(item.key, expected)))
        assertNull(NotificationTap.cardTarget(item.key)); assertNull(NotificationTap.cardTarget("revision:broken:" + item.key))
    }

    @Test fun archivedReadExpiredHiddenOrRevokedRowsNeverResolveEvenInSourceMode() {
        val sourceMode = UiConfig(notificationDetailMode = NotificationDetailMode.SOURCE)
        listOf(row.copy(listScope = ChatListScope.ARCHIVED), row.copy(previewDirection = PreviewDirection.OUTGOING),
            row.copy(listScope = ChatListScope.UNKNOWN), row.copy(unread = 0)).forEach { assertNull(select(live(it), sourceMode)) }
        assertNull(select(live(hidden = WebMessages.hide(emptyMap(), item.key, now, Long.MAX_VALUE))))
        assertNull(select(null)); assertNull(NotificationTap.selected(item, expected, sourceMode, InboxRules(), now + 86_400_001))
        assertNull(select(item, sourceMode.copy(notificationRules = mapOf(item.packageName to UiNotificationMode.MUTE))))
        assertNull(select(item, rules = InboxRules(listOf(TeachRule(TeachAction.NEVER_APP, item.packageName, "Test")))))
        assertNull(WebMessages.openList(source.copy(state = WebSourceState.entries.first { it != WebSourceState.SYNCED }), item.key, item) { error("Revoked source read") })
    }

    @Test fun previewIsNotAnExportedOrLockscreenEntryPoint() {
        val path = listOf("src/main/AndroidManifest.xml", "app/src/main/AndroidManifest.xml").map { java.io.File(it) }.first { it.exists() }
        val activities = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(path).getElementsByTagName("activity")
        val activity = (0 until activities.length).map { activities.item(it) as org.w3c.dom.Element }
            .single { it.getAttribute("android:name") == ".FocusedNotificationActivity" }
        for (attr in listOf("exported", "showWhenLocked")) assertEquals("false", activity.getAttribute("android:$attr"))
        for (attr in listOf("excludeFromRecents", "noHistory")) assertEquals("true", activity.getAttribute("android:$attr"))
        assertEquals(0, activity.getElementsByTagName("intent-filter").length)
    }

    @Test fun dismissDoesNotHideAReplacementWithTheSameChatKeyAndParsedMinute() {
        val hidden = WebMessages.hide(emptyMap(), WebMessages.hiddenRevision(item), now, Long.MAX_VALUE)
        assertNull(live(hidden = hidden))
        assertEquals("Changed", live(row.copy(preview = "Ari: Changed"), hidden)?.text)
    }

    @Test fun nativeAuthenticationActionsStayWithProviderAndSecretsCannotReachReview() {
        val native = item.copy(key = "native", packageName = "com.azure.authenticator", app = "Authenticator",
            incomingWhatsAppPreview = false, canReply = true, actions = listOf("Approve", "Deny"))
        assertTrue(NotificationTap.providerOnly(native)); assertFalse(InboxReply.eligible(native))
        for (mode in NotificationDetailMode.entries) assertEquals(NotificationTap.Destination.SOURCE, NotificationTap.destination(native, mode, true))
        assertEquals(RowActions(RowAction.OpenProvider("Authenticator"), emptyList()),
            InboxModel.actionsFor(NeedsRow("id", "Device", false, listOf(native))))
        for (text in listOf("123456", "Your OTP is 123456", "password: dont-forward")) assertNull(InboxReply(item).edit(text).review())
        assertNotNull(InboxReply(item).edit("Thanks for the update").review())
    }

    @Test fun aPhoneNotificationOpensItsAppNotLumosPreview() {
        val native = item.copy(key = "native-mail", packageName = "com.google.android.gm", app = "Gmail", title = "[Test] Your return",
            incomingWhatsAppPreview = false)
        for (mode in NotificationDetailMode.entries) assertEquals(NotificationTap.Destination.SOURCE, NotificationTap.destination(native, mode, false))
    }

    @Test fun webDisclosureDoesNotClaimHistoryOrAnExactChatHandoff() {
        val copy = FocusedMessageCopy.forItem(item)
        assertEquals("Message preview", copy.heading)
        assertEquals("Draft a reply", copy.draftAction)
        assertEquals("Open WhatsApp Web", copy.openAction)
        assertEquals("Reply draft", copy.fieldLabel)
        assertTrue(copy.limitation!!.contains("latest captured message") && copy.limitation.contains("chat list"))
        val launch = WebMessages.openList(source, item.key, item) { listOf(item) }
        assertEquals(url, launch?.url)
    }

    @Test fun nativeReplyKeepsTheExactSelectedThreadAndDoesNotOfferWebHandoff() {
        val native = item.copy(key = "native-message", packageName = "com.example.test", app = "[Test] Messages",
            incomingWhatsAppPreview = false, canReply = true)
        val copy = FocusedMessageCopy.forItem(native)
        assertEquals("Reply", copy.draftAction)
        assertEquals("Open original notification", copy.openAction)
        assertNull(copy.limitation)
        val reviewed = InboxReply(native).edit("[Test] Thanks for your message").review()!!
        assertFalse(reviewed.web)
        assertEquals(native.conversation, reviewed.recipient)
        assertTrue(reviewed.matches(native))
        assertFalse(reviewed.matches(native.copy(conversation = "[Test] Another chat")))
        assertFalse(reviewed.matches(native.copy(canReply = false)))
    }
}
