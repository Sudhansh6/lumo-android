package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalContextIndexTest {
    @Test fun appSessionRowsAreBoundedAndExcludeLumo() {
        val now = 1_800_000_000_000L
        val row = LocalContextIndexRules.appSession("com.example.maps", "com.example.lumo", "Maps", now - 10_000, 600_000, now)
        assertNotNull(row)
        assertEquals("app_session:com.example.maps", row!!.hit.id)
        assertEquals("app_session", row.hit.source)
        assertTrue(row.hit.body.contains("10 min"))
        assertNull(LocalContextIndexRules.appSession("com.example.lumo", "com.example.lumo", "Lumo", now, 1, now))
        assertNull(LocalContextIndexRules.appSession("com.example.old", "com.example.lumo", "Old", now - 25 * 60 * 60 * 1_000, 1, now))
    }

    @Test fun locationIsRoundedToAnApproximateLocalLabel() {
        assertEquals("Approximate area 13.0, 77.6", LocalContextIndexRules.coarsePlaceLabel(12.9716, 77.5946))
        assertNull(LocalContextIndexRules.coarsePlaceLabel(Double.NaN, 77.5))
        assertNull(LocalContextIndexRules.coarsePlaceLabel(91.0, 77.5))
    }
}
