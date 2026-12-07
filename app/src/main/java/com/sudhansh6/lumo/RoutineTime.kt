package com.sudhansh6.lumo

import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * A `time` routine's window, as a structured `match`: `<days> HH:mm-HH:mm`, where days is `daily`, `weekdays`,
 * `weekends` or a comma list of `mon`…`sun` ("weekdays 07:30-09:00", "sat,sun 10:00-12:00"). A window may cross
 * midnight ("daily 22:00-01:00"). The cloud model writes this field from the user's words; the phone only parses
 * this one fixed format and never interprets free text.
 */
internal data class RoutineTime(val days: Set<DayOfWeek>, val start: LocalTime, val end: LocalTime) {
    /** The [from, until) windows that touch the next [hours] hours, in epoch ms, oldest first. */
    fun windows(now: ZonedDateTime, hours: Long = 36): List<LongRange> {
        val horizon = now.plusHours(hours)
        return (-1L..(hours / 24 + 1)).mapNotNull { offset ->
            val day = now.toLocalDate().plusDays(offset)
            if (day.dayOfWeek !in days) return@mapNotNull null
            val from = day.atTime(start).atZone(now.zone)
            val until = (if (end > start) day else day.plusDays(1)).atTime(end).atZone(now.zone)
            if (until.isBefore(now) || until == now || from.isAfter(horizon)) null
            else from.toInstant().toEpochMilli() until until.toInstant().toEpochMilli()
        }
    }

    /** "Weekdays 07:30–09:00" in the user's clock. */
    fun describe(use24h: Boolean, locale: Locale = Locale.getDefault()): String {
        val clock = DateTimeFormatter.ofPattern(if (use24h) "HH:mm" else "h:mm a", locale)
        val dayText = when (days) {
            DayOfWeek.entries.toSet() -> "Daily"
            WEEKDAYS -> "Weekdays"
            WEEKENDS -> "Weekends"
            else -> DayOfWeek.entries.filter { it in days }.joinToString(", ") { it.getDisplayName(java.time.format.TextStyle.SHORT, locale) }
        }
        return "$dayText ${clock.format(start)}–${clock.format(end)}"
    }

    companion object {
        private val WEEKDAYS = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
        private val WEEKENDS = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
        private val names = mapOf("mon" to DayOfWeek.MONDAY, "tue" to DayOfWeek.TUESDAY, "wed" to DayOfWeek.WEDNESDAY,
            "thu" to DayOfWeek.THURSDAY, "fri" to DayOfWeek.FRIDAY, "sat" to DayOfWeek.SATURDAY, "sun" to DayOfWeek.SUNDAY)
        private val format = Regex("""([a-z,]+) ([01]\d|2[0-3]):([0-5]\d)-([01]\d|2[0-3]):([0-5]\d)""")

        /** Null for anything but the exact format, or a window that starts and ends at the same minute. */
        fun parse(match: String): RoutineTime? {
            val m = format.matchEntire(match) ?: return null
            val days = when (val d = m.groupValues[1]) {
                "daily" -> DayOfWeek.entries.toSet()
                "weekdays" -> WEEKDAYS
                "weekends" -> WEEKENDS
                else -> d.split(',').map { names[it] ?: return null }.toSet().takeIf { it.size == d.split(',').size } ?: return null
            }
            val start = LocalTime.of(m.groupValues[2].toInt(), m.groupValues[3].toInt())
            val end = LocalTime.of(m.groupValues[4].toInt(), m.groupValues[5].toInt())
            return if (start == end) null else RoutineTime(days, start, end)
        }
    }
}
