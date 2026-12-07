package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/** Synthetic routines and launch logs only. */
class HomeRoutinesTest {
    private val zone = ZoneId.of("UTC")
    // Wednesday 2026-12-02.
    private fun at(h: Int, m: Int = 0, day: Int = 2) = ZonedDateTime.of(2026, 12, day, h, m, 0, 0, zone)
    @Test fun parsesOnlyTheFixedFormat() {
        val t = RoutineTime.parse("weekdays 07:30-09:00")!!
        assertEquals(5, t.days.size)
        assertEquals(setOf(DayOfWeek.SATURDAY, DayOfWeek.MONDAY), RoutineTime.parse("sat,mon 10:00-12:00")!!.days)
        listOf("", "every morning", "weekdays 7:30-09:00", "weekdays 07:30", "daily 09:00-09:00", "funday 10:00-11:00",
            "daily 24:00-01:00", "Weekdays 07:30-09:00", "daily 07:30-09:00 ").forEach { assertNull(it, RoutineTime.parse(it)) }
        assertEquals("Weekdays 07:30–09:00", t.describe(use24h = true, Locale.US))
    }


    @Test fun windowsCrossMidnightAndSkipOtherDays() {
        val night = RoutineTime.parse("daily 22:00-01:00")!!
        val w = night.windows(at(0, 30)).first() // yesterday 22:00 → today 01:00 is still open
        assertTrue(at(0, 30).toInstant().toEpochMilli() in w)
        assertEquals(at(1, 0).toInstant().toEpochMilli(), w.last + 1)
        val weekend = RoutineTime.parse("weekends 10:00-11:00")!!
        assertTrue(weekend.windows(at(9), hours = 36).isEmpty()) // Wednesday: nothing within 36 h
        assertEquals(at(10, day = 5).toInstant().toEpochMilli(), weekend.windows(at(9), hours = 24 * 4).first().first)
    }


    @Test fun appsForNowFavourThisHour() {
        val now = at(8).toInstant().toEpochMilli()
        val stats = mapOf("a.morning/.M" to LaunchStat(5, now - 86_400_000), "b.evening/.E" to LaunchStat(6, now - 86_400_000))
        val hours = mapOf("a.morning/.M" to IntArray(24).also { it[8] = 5 }, "b.evening/.E" to IntArray(24).also { it[20] = 6 })
        val ranked = HomeAppsNow.rank(stats, hours, hour = 8, now = now, limit = 4)
        assertEquals(listOf("a.morning/.M" to true, "b.evening/.E" to false), ranked)
        assertEquals("b.evening/.E", HomeAppsNow.rank(stats, hours, hour = 20, now = now, limit = 1).single().first)
    }


}
