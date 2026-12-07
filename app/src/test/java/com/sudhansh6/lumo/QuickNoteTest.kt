package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Test

/** Search's "New note: '<text>'" row appends one line to the end of today (invented [Test] text only). */
class QuickNoteTest {
    @Test
    fun appendsOneLineAfterWhatIsThere() {
        assertEquals("[Test] buy oat milk", QuickNote.appended("", "  [Test] buy oat milk "))
        assertEquals("[Test] call Priya\n[Test] buy oat milk", QuickNote.appended("[Test] call Priya\n\n", "[Test] buy oat milk"))
        assertEquals("[Test] call Priya", QuickNote.appended("[Test] call Priya", "   "))
    }
}
