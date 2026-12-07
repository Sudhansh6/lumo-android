package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Typed input replaces the old intent grammar. Native call review must still revalidate before the tap. */
class AskPhoneTest {
    @Test fun typedContactRequestOnlyPreparesAndAChangedOrLockedReviewNeverCalls() = runBlocking {
        val row = AskPhoneContact(1, 10, "test-contact", "[Test] Mira North", "2025550100")
        var rows = listOf(row)
        var block: AskPhoneBlock? = null
        val calls = mutableListOf<String>()
        val device = object : AskPhoneDevice {
            override fun deviceBlock() = block
            override fun contactsBlock() = block
            override fun elapsed() = 0L
            override suspend fun matches(name: String): List<AskPhoneContact> { assertEquals(row.name, name); return rows }
            override fun open() = false
            override fun call(number: String): PhoneDispatch { calls += number; return PhoneDispatch.SUBMITTED }
        }
        val phone = AskPhone(device)
        val review = phone.prepare(AskPhoneIntent.Name(row.name)) as AskPhoneStep.Review
        assertTrue(calls.isEmpty())
        rows = listOf(row.copy(number = "2025550101"))
        assertEquals(AskPhoneBlock.CHANGED.step(), phone.confirm(review) { null })
        rows = listOf(row)
        block = AskPhoneBlock.LOCKED
        assertEquals(AskPhoneBlock.LOCKED.step(), phone.confirm(review) { null })
        assertTrue(calls.isEmpty())
        block = null
        assertEquals(AskPhoneStep.Message("Call request submitted."), phone.confirm(review) { null })
        assertEquals(listOf(row.number), calls)
    }
}
