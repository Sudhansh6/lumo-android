package com.sudhansh6.lumo

import java.net.URI
import java.net.URLDecoder
import org.junit.Assert.*
import org.junit.Test

class ItemHandoffTest {
    @Test fun directionsPreserveOneEncodedDestination() {
        val destination = "Café & Gallery #2, 10 Test Way"
        val url = URI(MomentActions.directionsUrl(destination))
        val fields = url.rawQuery.split('&').map { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }.toMap()
        assertEquals("1", fields.getValue("api"))
        assertEquals(destination, fields.getValue("destination"))
        assertEquals("/maps/dir/", url.path)
        assertNull(url.fragment)
        assertNull(MomentActions.normalizedDestination(" "))
        assertNull(MomentActions.normalizedDestination("https://example.test/meeting"))
        assertNull(MomentActions.normalizedDestination("a\u202Eb"))
        assertEquals(destination, MomentActions.normalizedDestination("  $destination  "))
    }

    @Test fun notificationExactOpenRejectsGenericOrUnsafeHandoffs() {
        assertTrue(NotificationTap.exactContentEligible("test.mail", "test.mail", startsActivity = true, providerOnly = false))
        assertFalse(NotificationTap.exactContentEligible(null, "test.mail", startsActivity = true, providerOnly = false))
        assertFalse(NotificationTap.exactContentEligible("test.other", "test.mail", startsActivity = true, providerOnly = false))
        assertFalse(NotificationTap.exactContentEligible("test.mail", "test.mail", startsActivity = false, providerOnly = false))
        assertFalse(NotificationTap.exactContentEligible("test.mail", "test.mail", startsActivity = true, providerOnly = true))
    }

    @Test fun emailTargetsResolveOnlyTheExactCurrentRecord() {
        val address = "demo@example.test"
        val id = EmailIds.forEmail(address)
        val account = EmailAccount(id, address, "imap.example.test", folders = listOf(EmailFolder("INBOX")),
            state = EmailState.SYNCED, lastSyncAt = 100L)
        val first = EmailMessage("INBOX", 4, "fixture@example.test", subject = "Synthetic venue update", date = 75,
            text = "The appointment moved to Café North.")
        val sibling = first.copy(uid = 5)
        val swapped = first.copy(text = "A different appointment.")
        val targets = listOfNotNull(EmailRecordTap.target(EmailRules.hit(id, first)), EmailRecordTap.target(ContextBuilder.mail(id, first)))
        assertEquals(2, targets.size)
        for (target in targets) {
            assertEquals(first, EmailRecordTap.resolve(target, account, listOf(first, sibling)))
            assertNull(EmailRecordTap.resolve(target, account, listOf(swapped, sibling)))
            assertNull(EmailRecordTap.resolve(target, account.copy(state = EmailState.NEEDS_PASSWORD), listOf(first)))
            assertNull(EmailRecordTap.resolve(target, account.copy(folders = listOf(EmailFolder("Other"))), listOf(first)))
            assertNull(EmailRecordTap.resolve(target, account.copy(email = "second@example.test"), listOf(first)))
        }
        assertNull(EmailRecordTap.target(EmailRules.hit(id, first).copy(path = "email:unknown")))
    }
}
