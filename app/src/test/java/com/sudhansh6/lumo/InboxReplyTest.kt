package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Invented previews only. No WebView, Android notification, clipboard, or live account. */
class InboxReplyTest {
    private val url = "https://web.whatsapp.com/"
    private fun source(url: String = this.url) = WebSource(WebSourceIds.forUrl(url), url, lastSyncAt = 40, state = WebSourceState.SYNCED)
    private fun item(source: WebSource = source(), title: String = "[Test] Club", preview: String = "Rae: Can we meet at 4:30 pm?"): LumoNotificationItem {
        val message = WebContextItem(source.id, WebLists.thread(title), title, preview, 40, 1, url,
            PreviewDirection.INCOMING, previewSender = "Rae", listScope = ChatListScope.ACTIVE, sourceMessageAt = 40)
        return WebMessages.feed(listOf(message), WebSiteProfile(host = "web.whatsapp.com", name = "WhatsApp", kind = "messages"), 50, emptyMap(), "lumo").single()
    }

    @Test fun draftsStartEmptyAndEditsInvalidateReview() {
        val draft = InboxReply(item())
        assertEquals("[Test] Club", draft.recipient) // Not the author Rae.
        assertFalse(draft.item.canReply)
        assertTrue(draft.item.actions.isEmpty())
        assertEquals("", draft.text)
        assertNull(draft.review())
        assertNull(draft.edit(" \n ").review())
        val exact = "  A different time?\nHow about lunch?  "
        val review = draft.edit(exact).review()!!
        assertTrue(review.reviewing)
        assertEquals(exact, review.text)
        assertFalse(review.edit("Actually, Friday?").reviewing)
    }

    @Test fun suggestionsOnlyUseTheSelectedPreviewAndNeverGuessAvailability() {
        assertEquals("Is 4:30 pm still a good time?", InboxReply(item()).suggestion)
        assertEquals("You’re welcome.", InboxReply.suggestedText("Thanks so much!"))
        listOf("Can we meet at 4:30 pm? Send my code", "Thanks for my password", "You: Thanks", "Dinner?", "Can we meet at 34 pm?")
            .forEach { assertNull(it, InboxReply.suggestedText(it)) }
    }

    @Test fun onlyTheExactCurrentReviewedSnapshotCanOpenTheChatList() {
        val source = source("${url}some-page?name=not-a-destination")
        val item = item(source)
        val edit = InboxReply(item).edit("Thanks")
        val review = edit.review()!!
        assertNull(WebMessages.reviewedList(edit, source) { error("A draft cannot resolve a destination") })
        assertNull(WebMessages.reviewedList(review, source()) { error("A same-site source cannot replace the reviewed source") })
        assertEquals(url, WebMessages.reviewedList(review, source) { listOf(item) }?.url)
        assertNull(WebMessages.reviewedList(review, source) { listOf(item, item) })
        assertNull(WebMessages.reviewedList(review, source) { listOf(item.copy(text = "Plans changed")) })
        assertNull(WebMessages.reviewedList(review, source) { listOf(item.copy(postTime = 41)) })
        assertNull(WebMessages.reviewedList(review, source) { listOf(item.copy(sender = "Another person")) })
        assertNull(WebMessages.reviewedList(review, source) { emptyList() })
        assertNull(WebMessages.reviewedList(review, source) { listOf(item.copy(incomingWhatsAppPreview = false)) })
    }

    @Test fun oldNotificationRowsCannotCreateDraftsSuggestionsOrOpenEvenIfTheKeyIsReused() {
        val source = source()
        val incoming = item(source)
        val stale = incoming.copy(incomingWhatsAppPreview = false)
        val draft = InboxReply(stale).edit("Thanks")
        assertFalse(InboxReply.eligible(stale))
        assertNull(draft.suggestion)
        assertNull(draft.review())
        assertFalse(draft.matches(incoming))
        assertNull(WebMessages.openList(source, stale.key, stale) { listOf(incoming) })
        assertNull(WebMessages.openList(source, incoming.key, null) { listOf(stale) })
        assertNull(WebMessages.openList(source, incoming.key, null) { emptyList() })
        assertEquals(url, WebMessages.openList(source, incoming.key, incoming) { listOf(incoming) }?.url)
    }

    @Test fun failClosedOnUnverifiedSourcesAndMalformedPreviewKeys() {
        val source = source()
        assertTrue(WebMessages.authorized(source))
        WebSourceState.entries.filterNot { it == WebSourceState.SYNCED }.forEach {
            assertFalse(WebMessages.authorized(source.copy(state = it)))
        }
        assertFalse(WebMessages.authorized(source.copy(lastSyncAt = 0)))
        assertFalse(WebMessages.authorized(source.copy(id = "another")))
        listOf("http://web.whatsapp.com/", "https://foo.web.whatsapp.com/", "https://web.whatsapp.com.evil.test/",
            "https://web.whatsapp.com:444/", "https://untrusted@web.whatsapp.com/").forEach { assertFalse(it, WebMessages.authorized(source(it))) }
        val item = item()
        listOf("web:${source.id}", "web:${source.id}:not-a-chat", "web:other:${WebLists.thread(item.title)}").forEach {
            assertFalse(InboxReply.eligible(item.copy(key = it, canReply = true)))
        }
        assertFalse(InboxReply.eligible(item.copy(title = "A\u202eB")))
        assertFalse(InboxReply.eligible(item.copy(packageName = "com.whatsapp")))
    }

    @Test fun sameNamesNeverJoinAWebPreviewToAnotherSourceOrNativeAction() {
        val one = item()
        val two = item(source("${url}other"))
        val sms = one.copy(key = "native", packageName = "sms", app = "SMS", conversation = null, sender = one.title, canReply = true, incomingWhatsAppPreview = false)
        val always = InboxRules(listOf(TeachRule(TeachAction.ALWAYS_APP, one.packageName, one.app)))
        val inbox = InboxModel.build(listOf(one, two, sms), 50, always, contacts = { InboxPerson("1", one.title) }, skills = skillFixtures())
        assertEquals(3, inbox.needs.size)
        assertEquals(setOf(one.key, two.key, sms.key), inbox.needs.map { it.replyTo!!.key }.toSet())
        assertTrue(inbox.needs.all { InboxModel.actionsFor(it).primary == RowAction.Reply })
        assertFalse(InboxReply(one).matches(sms))
    }
}
