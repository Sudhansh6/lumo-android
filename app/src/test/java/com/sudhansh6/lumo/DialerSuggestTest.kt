package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Test

class DialerSuggestTest {
    private val ana = DialEntry("[Test] Ana Ruiz", "+1 (650) 555-0101")
    private val bo = DialEntry("[Test] Bo Chen", "650-555-0199")
    private val recentBo = DialEntry("", "+16505550199", lastCall = 10L, missed = true)
    private val book = DialBook(listOf(ana, bo), listOf(recentBo))

    private val namedBo = recentBo.copy(name = bo.name)

    @Test fun nothingTypedShowsRecentCallsNamedFromContacts() = assertEquals(listOf(namedBo), DialerSuggest.suggest("", book))

    @Test fun digitsMatchANumberAnywhere() = assertEquals(listOf(ana), DialerSuggest.suggest("0101", book))

    @Test fun digitsMatchANameOnTheKeypadLetters() {
        assertEquals(listOf(ana), DialerSuggest.suggest("262", book)) // A-N-A
        assertEquals(listOf(ana), DialerSuggest.suggest("7849", book)) // R-U-I-Z
    }

    @Test fun aRecentCallRanksFirstAndTheSameNumberShowsOnce() =
        assertEquals(listOf(namedBo, ana), DialerSuggest.suggest("650555", book))

    @Test fun lettersFromTheKeyboardMatchNames() = assertEquals(listOf(namedBo), DialerSuggest.suggest("chen", book))
}
