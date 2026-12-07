package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

class NotificationContentTest {
    @Test fun structuralCodeDetectionRemainsAvailableWithoutAnIndex() {
        assertTrue(NotificationContent.isOtpOrSecurityCode("[Test] Sign in", "Your verification code is 123456"))
        assertTrue(NotificationContent.isOtpOrSecurityCode("[Test] Message", "987654 is your OTP"))
        assertFalse(NotificationContent.isOtpOrSecurityCode("[Test] Meeting", "Lunch moved to 12:30"))
    }
    @Test fun androidMessagingStyleOverlapsDoNotDuplicateMessages() {
        val old = NotificationMessage("[Test] first", "[Test] Aster", 10)
        val duplicate = NotificationMessage("[Test] next", "[Test] Aster", 20)
        val latest = NotificationMessage("[Test] last", "[Test] Birch", 30)
        assertEquals(listOf(old, duplicate, duplicate, latest), mergeNotificationMessages(listOf(listOf(old, duplicate, duplicate), listOf(duplicate, latest))))
    }
    @Test fun diagnosticsCarryOnlyAllowlistedNamesAndNumericMetadata() {
        val metadata = NotificationCaptureMetadata("test.publisher", listOf(NotificationCaptureExtra.BIG_TEXT),
            bodyChars = 5011, bigTextChars = 5000, textChars = 11, lines = 0, messages = 0, historicMessages = 0, actions = 1, channel = true, picture = false)
        assertTrue(metadata.format().startsWith("pkg=test.publisher extras=[BIG_TEXT] bodyChars=5011 bigTextChars=5000"))
        assertTrue(metadata.copy(publisherPackage = "test.publisher\nnot-metadata").format().startsWith("pkg=unknown extras="))
    }
}
