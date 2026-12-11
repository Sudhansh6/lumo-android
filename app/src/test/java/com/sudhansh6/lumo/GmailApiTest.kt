package com.sudhansh6.lumo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** Gmail API parsing for "Use this phone's Google account". Invented messages only. */
class GmailApiTest {
    private fun b64(text: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())
    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject

    private val message = obj("""{
      "id":"18c2f0a1b2c3d4e5","labelIds":["UNREAD","INBOX","CATEGORY_UPDATES"],"internalDate":"1763500000000","snippet":"snip",
      "payload":{"mimeType":"multipart/mixed","headers":[
          {"name":"From","value":"Test Sender <sender@example.test>"},{"name":"To","value":"me@example.test"},
          {"name":"Subject","value":"[Test]  Trip\n plan"}],
        "parts":[
          {"mimeType":"multipart/alternative","parts":[
            {"mimeType":"text/plain","body":{"data":"${b64("Bring the map.\nSee you at 9.")}"}},
            {"mimeType":"text/html","body":{"data":"${b64("<p>ignored</p>")}"}}]},
          {"mimeType":"application/pdf","filename":"route.pdf","body":{"attachmentId":"a1","size":10}}]}}""")

    @Test
    fun authorizationFailureDistinguishesRegistrationFromAnUnknownResultWithoutEchoingDetails() {
        val notRegistered = GmailFailure.authorization(10, "[Test] private account text")
        assertEquals("Google doesn't recognize this Lumo build; check its Android app registration in Google Cloud.", notRegistered)
        assertEquals(notRegistered, GmailFailure.authorization(8, "[Test] UNREGISTERED_ON_API_CONSOLE me@example.test"))
        assertEquals(GmailFailure.NO_AUTH_RESULT, GmailFailure.authorization(8, "[Test] private account text"))
        assertEquals(GmailFailure.NO_AUTH_RESULT, GmailFailure.authorization(16, null))
        assertTrue(GmailFailure.authorization(7, null).contains("internet connection"))
    }

    @Test
    fun mailboxIdentityMustMatchTheChosenAccountExactly() {
        assertTrue(GmailParse.belongsToAccount("me@example.test", "ME@example.test"))
        assertFalse(GmailParse.belongsToAccount("me@example.test", "other@example.test"))
        assertFalse(GmailParse.belongsToAccount("me@example.test", "me+other@example.test"))
        assertFalse(GmailParse.belongsToAccount("me@example.test", null))
        assertFalse(GmailParse.belongsToAccount("", ""))
    }

    @Test
    fun connectingGmailCannotReplaceImapAndReauthorizationKeepsLabelsAndCursor() {
        val address = "test@example.test"
        val imap = EmailAccount(EmailIds.forEmail(address), address, "imap.example.test", 993)
        assertNull(EmailAccounts.googleAccount(address, imap, 2))
        val gmail = EmailAccounts.googleAccount(address, null, 2)!!
        val saved = gmail.copy(folders = listOf(EmailFolder("INBOX")), historyId = 14, messages = 7,
            state = EmailState.FAILED, error = "[Test] old error")
        assertEquals(saved.copy(state = EmailState.NEW, error = ""), EmailAccounts.googleAccount(address, saved, 10))
    }

    @Test
    fun profileSetupFailuresSurfaceTheCorrectRecovery() {
        assertTrue(GmailFailure.accountSetup(GmailApiSync.HttpError(403, "SERVICE_DISABLED")).contains("Gmail API"))
        assertTrue(GmailFailure.accountSetup(java.net.UnknownHostException()).contains("No internet"))
    }

    @Test
    fun messageBecomesTheSameEmailRowAsImap() {
        val m = GmailParse.message(message, listOf("INBOX"), 0L)!!
        assertEquals("INBOX", m.folder)
        assertEquals("18c2f0a1b2c3d4e5", GmailParse.id(m.uid))
        assertEquals("Test Sender <sender@example.test>", m.from)
        assertEquals("[Test] Trip plan", m.subject)
        assertEquals(1763500000000L, m.date)
        assertTrue(m.text, m.text.contains("Bring the map.") && !m.text.contains("ignored"))
        assertEquals(listOf("route.pdf"), m.attachments)
        assertTrue(m.unread)
        // Not in a chosen label: not stored. Ids above Long.MAX_VALUE round-trip.
        assertNull(GmailParse.message(message, listOf("SENT"), 0L))
        assertEquals("fedcba9876543210", GmailParse.id(GmailParse.uid("fedcba9876543210")!!))
        assertNull(GmailParse.uid("not-hex"))
    }

    @Test
    fun htmlOnlyMessagesAndHistoryAndLabels() {
        val html = obj("""{"id":"1a","labelIds":["INBOX"],"payload":{"mimeType":"text/html","headers":[],"body":{"data":"${b64("<div>Hello <b>there</b></div>")}"}}}""")
        assertTrue(GmailParse.message(html, listOf("INBOX"), 5L)!!.text.contains("Hello there"))
        val history = obj("""{"historyId":"900","history":[
          {"messagesAdded":[{"message":{"id":"aa","labelIds":["INBOX"]}},{"message":{"id":"bb","labelIds":["SENT"]}}]},
          {"messagesAdded":[{"message":{"id":"aa","labelIds":["INBOX"]}}]},{"labelsAdded":[]}]}""")
        assertEquals(listOf("aa"), GmailParse.historyAdded(history, listOf("INBOX")))
        assertEquals(listOf("aa", "bb"), GmailParse.historyAdded(history, listOf("INBOX", "SENT")))
        assertEquals(listOf("m1", "m2"), GmailParse.listIds(obj("""{"messages":[{"id":"m1"},{"id":"m2"}]}""")))
        val labels = GmailParse.labels(obj("""{"labels":[
          {"id":"Label_7","name":"Trips","type":"user"},{"id":"SPAM","name":"SPAM","type":"system"},
          {"id":"STARRED","name":"STARRED","type":"system"},{"id":"INBOX","name":"INBOX","type":"system"}]}"""))
        assertEquals(listOf("INBOX", "STARRED", "Label_7"), labels.map { it.first })
        assertEquals("Trips", labels.last().second)
    }
}
