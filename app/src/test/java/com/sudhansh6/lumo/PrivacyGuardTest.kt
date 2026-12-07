package com.sudhansh6.lumo

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PrivacyGuardTest {
    @Test fun deterministicRedactionAndRequestLocalRestoration() {
        for (text in listOf(
            "Your one-time passcode is 928321", "928321 is your verification code", "The api key is placeholder-secure-key",
            "password=abc123", "Bearer a-test-access-token", "-----BEGIN OPENSSH PRIVATE KEY-----", "ＯＴＰ: ９８７６５４", "p\u200Bassword: secret-value",
            "Account ending １０３９"
        )) assertNull(PrivacyPatterns.find("[Test] $text"))
        for ((raw, expected) in listOf(
            "Card 4111 1111 1111 1111 today" to "Card [card] today",
            "IBAN GB82 WEST 1234 5698 7654 32 to verify" to "IBAN [iban] to verify",
            "Account ending 1039" to "Account ending [account]", "Driver's license: F1002020" to "Driver's license: [account]",
            "ID 000-00-0000" to "ID [ssn]", "Debited $20.00 from the account" to "Debited [account] from the account",
            "Bank posted an amount of ₹1,234.56" to "Bank posted an amount of [account]",
            "+1 555 0100" to "[phone]", "(555) 010-0123" to "[phone]", "555.010.0123" to "[phone]", "+15550100123" to "[phone]",
            "ana@example.test" to "[email]", "PNR ABC12D" to "PNR [code]", "booking: 12345678" to "booking: [code]",
            "confirmation code: ABCDEF" to "confirmation code: [code]", "reference ref-1234" to "reference [code]",
            "order #123456" to "order #[code]", "ticket number: AB-1234567" to "ticket number: [code]", "ABC12D" to "[code]"
        )) {
            val text = "[Test] $raw"
            val request = PrivacyPatterns.Redaction(emptyList())
            val masked = request.redact(text, requireNotNull(request.find(text)))
            assertEquals("[Test] $expected", masked)
            assertEquals(text, request.restore(masked))
        }
        for (text in listOf("Download the password reset app", "Public museum admission is $20.00", "Buy 6 rolls", "Order shipped",
            "2026-12-05", "05.12.2026", "12/05/2026 at 10:30:00", "USD 12345678", "12345678 QAR", "$12345678", "$123,456.78", "12345678.90", "1234567")) {
            assertEquals(emptyList<PrivacySpan>(), PrivacyPatterns.find("[Test] $text"))
        }
        val request = PrivacyPatterns.Redaction(listOf("Ana Diaz", "Bo Test"))
        val first = "[Test] Ana Diaz: call +1 555 0100; card 4111 1111 1111 1111; PNR ABC12D"
        val masked = request.redact(first, requireNotNull(request.find(first)))
        assertEquals("[Test] [name1]: call [phone]; card [card]; PNR [code]", masked)
        assertEquals(first, request.restore(masked))
        val second = "[Test] Ana Diaz and Bo Test: ABC12D; +1 555 0101; sender Cy Test"
        assertEquals("[Test] [name1] and [name2]: [code]; [phone2]; sender [name3]",
            request.redact(second, requireNotNull(request.find(second, "Cy Test"))))
        val later = "[Test] Cy Test later"
        assertEquals("[Test] [name3] later", request.redact(later, requireNotNull(request.find(later))))
        val fresh = PrivacyPatterns.Redaction(listOf("Bo Test"))
        assertEquals("[Test] [name1]", fresh.redact("[Test] Bo Test", requireNotNull(fresh.find("[Test] Bo Test"))))
        assertEquals("[phone] [name1]", fresh.restore("[phone] [name1]").replace("Bo Test", "[name1]"))
        assertEquals(emptyList<PrivacySpan>(), PrivacyPatterns.find("[Test] Ana Diazes", listOf("Ana Diaz")))
        val namedPhone = PrivacyPatterns.Redaction(listOf("phone"))
        val phoneToken = namedPhone.redact("[Test] +1 555 0100", requireNotNull(namedPhone.find("[Test] +1 555 0100")))
        assertEquals(emptyList<PrivacySpan>(), namedPhone.find(phoneToken)) // Assembled prompts must not remask minted tokens.
        val quoted = PrivacyPatterns.Redaction(listOf("Ana \"Test\" Diaz"))
        val raw = "[Test] Ana \"Test\" Diaz"
        val token = quoted.redact(raw, requireNotNull(quoted.find(raw)))
        val restored = quoted.restore(JsonPrimitive(token))
        assertEquals(JsonPrimitive(raw), restored)
        assertEquals(restored, Json.parseToJsonElement(restored.toString()))
        assertEquals(restored.toString(), "\"" + quoted.restore(token, jsonEscaped = true) + "\"")
    }

    @Test fun guardMasksAndDropsOnThePhoneWithoutAnyCall() = kotlinx.coroutines.runBlocking {
        val guard = SemanticPrivacyGuard({ emptyList() })
        for (text in listOf("[Test] Calendar: Team catch-up tomorrow at 10:00.", "[Test] Note: Buy milk and return the library book.")) {
            val result = guard.inspect(text, sources = setOf(CloudSource.NOTES))
            assertEquals(PrivacyVerdict.ALLOW, result.verdict)
            assertEquals(text, result.cloudAllow()?.value)
        }
        val bank = guard.inspect("[Test] Bank: Your account ending 1039 has a balance of $1,234.56.", sources = setOf(CloudSource.NOTIFICATIONS))
        assertEquals(PrivacyVerdict.REDACT, bank.verdict)
        val masked = requireNotNull(bank.cloudAllow())
        assertFalse(masked.value.contains("1039") || masked.value.contains("1,234.56"))
        assertNull(bank.lockScreen)
        for (text in listOf("[Test] OTP: 928321", "[Test] password=abc123")) {
            val result = guard.inspect(text, sources = setOf(CloudSource.NOTIFICATIONS))
            assertEquals(PrivacyVerdict.DROP, result.verdict)
            assertEquals(PrivacyReason.SECRET, result.reason)
        }
        assertEquals(PrivacyReason.TOO_LONG, guard.inspect("[Test]".repeat(800), sources = setOf(CloudSource.NOTES)).reason)
        assertEquals(PrivacyReason.NO_SOURCE, guard.inspect("[Test] Routine").reason)
        val blockedContacts = SemanticPrivacyGuard({ throw SecurityException("[Test] Contacts unavailable") })
        assertEquals(PrivacyReason.CONTACTS_UNAVAILABLE, blockedContacts.inspect("[Test] Routine", sources = setOf(CloudSource.NOTES)).reason)
    }

    @Test fun ellipsisAndZeroWidthTextIsMaskedNotDropped() = kotlinx.coroutines.runBlocking {
        val guard = SemanticPrivacyGuard({ listOf("Chetan Dalal") })
        val result = guard.inspect("[Test] Chetan Dalal\u200c reached out about roles… write to test@example.com", sources = setOf(CloudSource.MAIL))
        assertEquals(PrivacyReason.APPROVED, result.reason)
        val sent = requireNotNull(result.egress).value
        assertTrue(sent, "[name1]" in sent && "[email]" in sent && "Chetan" !in sent)
    }

    @Test fun homeScreeningSharesOneRequestMask() = kotlinx.coroutines.runBlocking {
        val names = java.util.concurrent.atomic.AtomicInteger()
        val guard = SemanticPrivacyGuard({ names.incrementAndGet(); emptyList() })
        val candidates = (0..11).map { i -> Triple(CloudSource.NOTIFICATIONS, "[Test] Sender "+('A'+i)+": response is ready. Call +1 555 01"+(10+i), "Sender "+('A'+i)) }
        val results = ContextBuilder.inspectHome(candidates, guard)
        assertEquals(1, names.get())
        assertEquals(candidates.map { it.second }, results.map { result ->
            assertEquals(PrivacyVerdict.REDACT, result.verdict)
            val approved = requireNotNull(result.cloudAllow())
            approved.restore(approved.value)
        })
    }
}
