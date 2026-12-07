package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Generic Email account (IMAP) rules. Invented messages only; no server is contacted. */
class EmailRulesTest {
    private fun msg(uid: Long, date: Long, folder: String = "INBOX", text: String = "body") =
        EmailMessage(folder, uid, "[Test] Asha <asha@example.test>", "", "[Test] Subject $uid", date, text)

    @Test
    fun presetsCoverGmailOutlookYahooICloudAndOtherDomainsNeedAHost() {
        assertEquals("imap.gmail.com", EmailPresets.forEmail("someone@gmail.com")?.host)
        assertEquals("imap.gmail.com", EmailPresets.forEmail("someone@GoogleMail.com")?.host)
        assertEquals("outlook.office365.com", EmailPresets.forEmail("someone@hotmail.co.uk")?.host)
        assertEquals("outlook.office365.com", EmailPresets.forEmail("someone@outlook.com")?.host)
        assertEquals("imap.mail.yahoo.com", EmailPresets.forEmail("someone@yahoo.co.in")?.host)
        assertEquals("imap.mail.me.com", EmailPresets.forEmail("someone@icloud.com")?.host)
        assertNull(EmailPresets.forEmail("someone@example.test"))
        assertTrue(EmailPresets.all.all { it.port == 993 && it.passwordHelp.isNotBlank() })
    }

    @Test
    fun bodyPrefersPlainTextAndReducesHtml() {
        assertEquals("Hello\n\nthere", EmailRules.bodyText("Hello\r\n\r\n\r\n\r\nthere", "<p>ignored</p>"))
        val html = "<html><head><style>p{}</style></head><body><p>Trip&nbsp;plan</p><ul><li>Tent</li><li>Stove &amp; fuel</li></ul>" +
            "<script>x()</script>Line<br>two &#8364;5</body></html>"
        val text = EmailRules.bodyText(null, html)
        assertTrue(text, text.contains("Trip plan"))
        assertTrue(text, text.contains("• Tent") && text.contains("• Stove & fuel"))
        assertTrue(text, text.contains("Line\ntwo €5"))
        assertFalse(text, text.contains("x()") || text.contains("p{}") || text.contains("<"))
        assertEquals(EmailRules.MAX_TEXT, EmailRules.bodyText("a".repeat(EmailRules.MAX_TEXT + 50), null).length)
    }

    @Test
    fun mergeKeepsNewestOncePerFolderAndUidWithinTheCap() {
        val old = listOf(msg(1, 100), msg(2, 200), msg(2, 200, folder = "Receipts"))
        val (kept, dropped) = EmailRules.merge(old, listOf(msg(3, 300), msg(2, 250)), cap = 3)
        assertEquals(listOf(3L, 2L, 2L), kept.map { it.uid })
        assertEquals(250L, kept[1].date) // the incoming copy wins
        assertEquals(listOf(1L), dropped.map { it.uid })
    }

    @Test
    fun indexRowsAreSourceEmailWithSenderFolderAttachmentsAndBody() {
        val m = msg(7, 1000, folder = "Receipts", text = "Your order shipped").copy(attachments = listOf("invoice.pdf", "label.png"))
        val hit = EmailRules.hit("m-abc", m)
        assertEquals("email", hit.source)
        assertEquals("[Test] Subject 7", hit.title)
        assertTrue(hit.body, hit.body.contains("[Test] Asha") && hit.body.contains("Receipts") && hit.body.contains("Attachments: invoice.pdf, label.png"))
        assertTrue(hit.body.contains("Your order shipped"))
        assertEquals(EmailRules.indexId("m-abc", m), hit.id)
        assertFalse(EmailRules.indexId("m-abc", m) == EmailRules.indexId("m-abc", m.copy(folder = "INBOX")))
        assertFalse(EmailRules.hit("m-abc", msg(8, 1)).body.contains("INBOX"))
        assertEquals("(no subject)", EmailRules.hit("m-abc", m.copy(subject = "")).title)
    }

    @Test
    fun firstSyncIsThirtyDaysThenIncrementalByUidUntilTheFolderIsRenumbered() {
        assertTrue(EmailRules.firstSync(EmailFolder("INBOX"), 5))
        assertFalse(EmailRules.firstSync(EmailFolder("INBOX", uidValidity = 5, lastUid = 40), 5))
        assertTrue(EmailRules.firstSync(EmailFolder("INBOX", uidValidity = 5, lastUid = 40), 6))
        val now = 40L * 24 * 60 * 60 * 1000
        assertEquals(10L * 24 * 60 * 60 * 1000, EmailRules.since(now))
    }

    @Test
    fun dueEveryFifteenMinutesExceptWhenThePasswordWasRefused() {
        val now = 10_000_000L
        val account = EmailAccount("m-1", "a@example.test", "imap.example.test", lastTriedAt = now - 16 * 60_000L, state = EmailState.SYNCED)
        assertTrue(EmailRules.due(account, now))
        assertFalse(EmailRules.due(account.copy(lastTriedAt = now - 5 * 60_000L), now))
        assertFalse(EmailRules.due(account.copy(state = EmailState.NEEDS_PASSWORD), now))
    }

    @Test
    fun idsAndFolderLists() {
        assertEquals(EmailIds.forEmail("Asha@Example.test"), EmailIds.forEmail(" asha@example.test "))
        assertTrue(EmailIds.isSafe(EmailIds.forEmail("asha@example.test")))
        assertFalse(EmailIds.isSafe("w-0123456789abcdef01234567") || EmailIds.isSafe("../m-1"))
        assertEquals(listOf("INBOX", "Receipts"), EmailRules.parseFolders("INBOX, Receipts,\nINBOX"))
        assertEquals(listOf("INBOX"), EmailRules.parseFolders(" "))
    }
}
