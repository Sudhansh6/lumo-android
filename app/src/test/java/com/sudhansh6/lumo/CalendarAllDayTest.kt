package com.sudhansh6.lumo

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarAllDayTest {
    @Test fun allDayEventStaysOnItsOwnDateInTheUsersZone() {
        val la = ZoneId.of("America/Los_Angeles")
        val sundayUtc = LocalDate.of(2026, 12, 6).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        // Read as local time this was "Sat 16:00"; it must be Sunday 00:00 in Los Angeles.
        assertEquals(LocalDate.of(2026, 12, 6).atStartOfDay(la).toInstant().toEpochMilli(), ContextStore.allDayLocal(sundayUtc, la))
    }

    @Test fun allDayFactReachesTheRow() {
        val e = CalendarContext(1, "[Test] Day off", 0, 86_400_000, allDay = true, blocksTime = false)
        assertEquals(true, "all-day" in ContextBuilder.calendar(e).facts)
    }
}
