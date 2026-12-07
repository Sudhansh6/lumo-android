package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

class LumoPhoneEntryTest {
    private val number = "+44 (7700) 900-123"
    private val canonical = "+447700900123"
    private val actions = mutableListOf<String>()
    private fun tap(raw: String = number, unlocked: () -> Boolean = { true }, emergency: Boolean? = false,
                    access: Boolean = true, keypad: Boolean = true, system: Boolean = true,
                    submit: () -> Boolean = { true }) = LumoPhoneEntry.dispatch(raw, unlocked, { emergency }, { access },
        { actions += "keypad:$it"; keypad }, { actions += "system:$it"; system }, { actions += "submit:$it"; submit() })

    @Test fun onlyReviewedOrdinaryNumberCanSubmitAndUsesCanonicalDigits() {
        assertEquals(PhoneDispatch.SUBMITTED, tap())
        assertEquals(listOf("submit:$canonical"), actions)
        actions.clear()
        assertEquals(PhoneDispatch.KEYPAD, tap(access = false))
        assertEquals(listOf("keypad:$canonical"), actions)
        actions.clear()
        assertEquals(PhoneDispatch.UNAVAILABLE, tap(access = false, keypad = false))
        assertEquals(listOf("keypad:$canonical"), actions)
    }

    @Test fun lockedInvalidAndIndeterminateNumbersDoNotNavigateOrSubmit() {
        assertEquals(PhoneDispatch.UNAVAILABLE, tap(unlocked = { false }))
        var checks = 0
        assertEquals(PhoneDispatch.UNAVAILABLE, tap(unlocked = { checks++ == 0 }))
        assertEquals(PhoneDispatch.UNAVAILABLE, tap(emergency = null))
        for (bad in listOf("", "1", "12345", "tel:123456789", "*67 12345678", "*#06#", "123456;ext=4", "123456,88", "123456#",
            "123456?x=7", "123456\n", "123456@host", "sip:user@host", "123%23456", "+1+234567", "1234567890123456", "１２３４５６")) {
            assertEquals(bad, PhoneDispatch.UNAVAILABLE, tap(bad))
        }
        assertTrue(actions.isEmpty())
    }

    @Test fun emergencyAlwaysOpensTheSystemKeypadAndNeverPlacesTheCall() {
        for (short in listOf("112", "911", "999")) {
            actions.clear()
            assertEquals(PhoneDispatch.SYSTEM_DIALER, tap(short, emergency = short == "999", access = false))
            assertEquals(listOf("system:$short"), actions)
        }
        actions.clear()
        assertEquals(PhoneDispatch.UNAVAILABLE, tap("112", system = false))
        assertEquals(listOf("system:112"), actions)
    }

    @Test fun noFalseSuccessOrAutomaticRetryWhenTelecomFails() {
        assertEquals(PhoneDispatch.UNAVAILABLE, tap(submit = { false }))
        assertEquals(PhoneDispatch.UNAVAILABLE, tap(submit = { throw IllegalStateException() }))
        assertEquals(listOf("submit:$canonical", "submit:$canonical"), actions)
        actions.clear()
        assertEquals(PhoneDispatch.KEYPAD, tap(submit = { throw SecurityException() }))
        assertEquals(listOf("submit:$canonical", "keypad:$canonical"), actions)
    }
}
