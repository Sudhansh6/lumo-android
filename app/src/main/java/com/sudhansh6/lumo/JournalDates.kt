package com.sudhansh6.lumo

import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.MonthDay

/**
 * NOTE-3: dates written naturally as their own line ("Nov 17", "Monday, 17 November", "17/11/2026",
 * "2026-11-17", "Yesterday") become the journal's @date markers. Pure, so the grammar is unit-tested.
 */
object JournalDates {
    private val months = mapOf(
        "jan" to 1, "january" to 1, "feb" to 2, "february" to 2, "mar" to 3, "march" to 3, "apr" to 4, "april" to 4,
        "may" to 5, "jun" to 6, "june" to 6, "jul" to 7, "july" to 7, "aug" to 8, "august" to 8,
        "sep" to 9, "sept" to 9, "september" to 9, "oct" to 10, "october" to 10, "nov" to 11, "november" to 11,
        "dec" to 12, "december" to 12
    )
    private val weekdays = mapOf(
        "mon" to DayOfWeek.MONDAY, "monday" to DayOfWeek.MONDAY, "tue" to DayOfWeek.TUESDAY, "tues" to DayOfWeek.TUESDAY,
        "tuesday" to DayOfWeek.TUESDAY, "wed" to DayOfWeek.WEDNESDAY, "wednesday" to DayOfWeek.WEDNESDAY,
        "thu" to DayOfWeek.THURSDAY, "thur" to DayOfWeek.THURSDAY, "thurs" to DayOfWeek.THURSDAY, "thursday" to DayOfWeek.THURSDAY,
        "fri" to DayOfWeek.FRIDAY, "friday" to DayOfWeek.FRIDAY, "sat" to DayOfWeek.SATURDAY, "saturday" to DayOfWeek.SATURDAY,
        "sun" to DayOfWeek.SUNDAY, "sunday" to DayOfWeek.SUNDAY
    )
    private val iso = Regex("""(\d{4})[-/.](\d{1,2})[-/.](\d{1,2})""")
    private val numeric = Regex("""(\d{1,2})[-/.](\d{1,2})[-/.](\d{4})""") // day first, as written in India and Europe
    private val dayMonth = Regex("""(\d{1,2})(?:st|nd|rd|th)?(?:\s+of)?\s+([a-z]+)\.?(?:,?\s+(\d{4}))?""")
    private val monthDay = Regex("""([a-z]+)\.?\s+(\d{1,2})(?:st|nd|rd|th)?(?:,?\s+(\d{4}))?""")

    /**
     * The date a whole line names, or null. Accepts an optional "#"/"@" prefix, a leading weekday (which
     * must match), and a trailing ":" or ".". A date without a year is its latest occurrence on or before
     * [today]. Only lines that are just a date count, so prose that mentions a date is never a marker.
     */
    fun line(raw: String, today: LocalDate): LocalDate? {
        var text = raw.trim().lowercase().trimStart('#', '@', ' ').trimEnd(':', '.', ' ')
        if (text.isEmpty() || text.length > 40) return null
        when (text) {
            "today" -> return today
            "yesterday" -> return today.minusDays(1)
        }
        var weekday: DayOfWeek? = null
        Regex("""^([a-z]+)\.?,?\s+(.+)$""").matchEntire(text)?.let { match ->
            weekdays[match.groupValues[1]]?.let { weekday = it; text = match.groupValues[2] }
        }
        val date = iso.matchEntire(text)?.let { of(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt()) }
            ?: numeric.matchEntire(text)?.let { of(it.groupValues[3].toInt(), it.groupValues[2].toInt(), it.groupValues[1].toInt()) }
            ?: dayMonth.matchEntire(text)?.let { named(months[it.groupValues[2]], it.groupValues[1], it.groupValues[3], today) }
            ?: monthDay.matchEntire(text)?.let { named(months[it.groupValues[1]], it.groupValues[2], it.groupValues[3], today) }
            ?: return null
        return date.takeIf { weekday == null || it.dayOfWeek == weekday }
    }

    private fun of(year: Int, month: Int, day: Int): LocalDate? = try { LocalDate.of(year, month, day) } catch (_: DateTimeException) { null }

    private fun named(month: Int?, day: String, year: String, today: LocalDate): LocalDate? {
        month ?: return null
        if (year.isNotEmpty()) return of(year.toInt(), month, day.toInt())
        val monthDay = try { MonthDay.of(month, day.toInt()) } catch (_: DateTimeException) { return null }
        val thisYear = if (monthDay.isValidYear(today.year)) monthDay.atYear(today.year) else null
        return thisYear?.takeIf { it <= today } ?: generateSequence(today.year - 1) { it - 1 }.take(8)
            .firstOrNull(monthDay::isValidYear)?.let(monthDay::atYear)
    }
}

/**
 * NOTE-3: in [date]'s text, each line that is just a past or present date becomes that day's @date marker:
 * the line and the text below it (to the next date line or block) move to that day, appended after what it
 * already holds. Blocks and media never move, and dates after [today] stay text (the feed doesn't show them).
 */
fun Journal.promoteDates(date: LocalDate, today: LocalDate): Journal {
    val sectionIndex = sections.indexOfFirst { it.date == date }.takeIf { it >= 0 } ?: return this
    val section = sections[sectionIndex]
    val lines = NoteBody.lines(section.body)
    val removed = BooleanArray(lines.size)
    val moves = LinkedHashMap<LocalDate, MutableList<String>>()
    for (part in NoteBody.parts(lines).filterIsInstance<BodyPart.Text>()) {
        val run = part.lineStart until (part.lineStart + part.lineCount).coerceAtMost(lines.size)
        val marks = run.mapNotNull { i -> JournalDates.line(lines[i], today)?.let { i to it } }
        marks.forEachIndexed { m, (at, target) ->
            if (target == date || target > today) return@forEachIndexed
            val end = marks.getOrNull(m + 1)?.first ?: (run.last + 1)
            val moved = lines.subList(at + 1, end).dropLastWhile(String::isBlank)
            for (i in at until end) removed[i] = true
            moves.getOrPut(target) { mutableListOf() } += moved
        }
    }
    if (moves.isEmpty()) return this
    val kept = lines.filterIndexed { i, _ -> !removed[i] }.joinToString("\n").trimEnd('\n')
    var updated = sections.toMutableList()
    updated[sectionIndex] = section.copy(body = "$kept\n")
    for ((target, moved) in moves) {
        val text = moved.joinToString("\n").trimStart('\n')
        val at = updated.indexOfFirst { it.date == target }
        if (at >= 0) {
            val base = updated[at].body.trimEnd('\n')
            val body = when {
                text.isEmpty() -> updated[at].body
                base.isEmpty() -> "$text\n"
                else -> "$base\n\n$text\n"
            }
            updated[at] = updated[at].copy(body = body)
        } else {
            val insert = updated.indexOfFirst { it.date > target }.takeIf { it >= 0 } ?: updated.size
            updated.add(insert, JournalSection(target, if (text.isEmpty()) "\n" else "$text\n", headingHasNewline = true))
        }
    }
    updated = updated.mapIndexed { i, s -> if (i < updated.lastIndex && s.separatorAfter.isEmpty()) s.copy(separatorAfter = "\n") else s }.toMutableList()
    // Round-trip, so the result is exactly what a re-read of the file would give.
    return Journal.parse(copy(sections = updated).serialize())
}
