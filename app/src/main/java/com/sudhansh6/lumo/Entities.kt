package com.sudhansh6.lumo

import com.sudhansh6.lumo.Airports.Airport

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.Month
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.util.Locale

@Serializable
enum class EntityType {
    @SerialName("airport") AIRPORT, @SerialName("place") PLACE, @SerialName("date") DATE,
    @SerialName("time") TIME, @SerialName("person") PERSON, @SerialName("app") APP,
    @SerialName("count") COUNT;
    val wire get() = name.lowercase(Locale.ROOT)
}

/** Offsets are UTF-16, end-exclusive, matching Android text and the WebView's string offsets. */
@Serializable
data class Entity(val type: EntityType, val value: String, val label: String, val start: Int, val end: Int)

/** Exact on-phone names and structural dates/numbers, not an intent parser. Ambiguous names keep all candidates. */
internal class Entities(val airports: List<Airport>, names: List<Name> = emptyList()) {
    data class Name(val type: EntityType, val value: String, val label: String, val aliases: List<String> = listOf(label))
    private val codes = airports.associateBy { it.code }
    private val international = airports.filter { "International" in it.name }.mapTo(HashSet()) { it.code }
    // Everyday names for a city's main airports ("vegas"), on top of each airport's city and full name.
    private val nicknames = mapOf("vegas" to listOf("LAS"), "sf" to listOf("SFO"), "nyc" to listOf("JFK", "LGA", "EWR"),
        "la" to listOf("LAX"), "dc" to listOf("DCA", "IAD"), "bay area" to listOf("SFO", "OAK", "SJC"))
    private val lexicon = (names + airports.map { Name(EntityType.AIRPORT, it.code, it.name, listOf(it.city, it.name)) } +
        nicknames.flatMap { (alias, list) -> list.mapNotNull { code -> codes[code]?.let { Name(EntityType.AIRPORT, it.code, it.name, listOf(alias)) } } })
        .flatMap { name -> name.aliases.filter { it.isNotBlank() }.map { normalize(it) to name } }.groupBy({ it.first }, { it.second })
    private val weekdays = DayOfWeek.entries.associateBy { it.getDisplayName(TextStyle.FULL, Locale.ENGLISH).lowercase(Locale.ROOT) }
    private val notCodes = setOf("for", "and", "the", "can", "own", "you", "are", "not", "all", "any", "how", "who", "why", "may", "its", "one", "now", "out", "via", "via")
    private val words = Regex("[\\p{L}\\p{M}\\p{N}]+(?:['’.-][\\p{L}\\p{M}\\p{N}]+)*")
    private val date = Regex("(?<![\\p{L}\\d-])(?:\\d{4}-\\d{2}-\\d{2}|\\d{1,2} [\\p{L}]{3,9}(?: \\d{4})?|[\\p{L}]{3,9} \\d{1,2}(?:,? \\d{4})?)(?![\\p{L}\\d-])")
    private val time = Regex("(?i)(?<![\\p{L}\\d:])(?:[01]?\\d|2[0-3]):[0-5]\\d(?: ?[ap]m)?(?![\\p{L}\\d:])|(?<![\\p{L}\\d:])(?:0?[1-9]|1[0-2]) ?[ap]m(?![\\p{L}\\d:])")
    private val count = Regex("(?<![\\p{L}\\d.+-])\\d+(?![\\p{L}\\d.-])")
    private val months = Month.entries.flatMap { m -> listOf(TextStyle.SHORT, TextStyle.FULL).map { m.getDisplayName(it, Locale.ENGLISH).lowercase(Locale.ROOT) to m.value } }.toMap()

    fun recognize(text: String, now: ZonedDateTime = ZonedDateTime.now()): List<Entity> {
        val found = mutableListOf<Entity>()
        date.findAll(text).forEach { m -> parseDate(m.value, now.toLocalDate())?.let { found += Entity(EntityType.DATE, it.toString(), m.value, m.range.first, m.range.last + 1) } }
        // These are a closed date vocabulary, not natural-language intent rules.
        words.findAll(text).forEach { m ->
            val day = when (m.value.lowercase(Locale.ROOT)) { "today" -> 0L; "tomorrow" -> 1L; "yesterday" -> -1L; else -> null }
            if (day != null) found += Entity(EntityType.DATE, now.toLocalDate().plusDays(day).toString(), m.value, m.range.first, m.range.last + 1)
            // "friday", "this friday", "next friday": the coming one (a week out when it is today).
            weekdays[m.value.lowercase(Locale.ROOT)]?.let { weekday ->
                val ahead = ((weekday.value - now.dayOfWeek.value + 7) % 7).let { if (it == 0) 7 else it }
                val lead = Regex("(?i)\\b(next|this|on)\\s+$").find(text.substring(0, m.range.first))
                found += Entity(EntityType.DATE, now.toLocalDate().plusDays(ahead.toLong()).toString(), text.substring(lead?.range?.first ?: m.range.first, m.range.last + 1),
                    lead?.range?.first ?: m.range.first, m.range.last + 1)
            }
        }
        time.findAll(text).forEach { m -> parseTime(m.value)?.let { found += Entity(EntityType.TIME, it.toString(), m.value, m.range.first, m.range.last + 1) } }
        val tokens = words.findAll(text).toList()
        tokens.forEachIndexed { at, token ->
            // "SFO", or "sfo" when it is a major airport's code and not an everyday word.
            (codes[token.value] ?: token.value.takeIf { it.length == 3 && it.lowercase(Locale.ROOT) !in notCodes }?.uppercase(Locale.ROOT)
                ?.takeIf { it in international }?.let(codes::get))
                ?.let { found += Entity(EntityType.AIRPORT, it.code, it.code, token.range.first, token.range.last + 1) }
            for (end in at until minOf(at + 12, tokens.size)) {
                val last = tokens[end]
                val phrase = text.substring(token.range.first, last.range.last + 1)
                lexicon[normalize(phrase)].orEmpty().forEach { name ->
                    found += Entity(name.type, name.value, name.label, token.range.first, last.range.last + 1)
                }
            }
        }
        count.findAll(text).forEach { m ->
            if (found.none { m.range.first < it.end && m.range.last >= it.start })
                found += Entity(EntityType.COUNT, m.value, m.value, m.range.first, m.range.last + 1)
        }
        return found.distinct().filter { e -> found.none { other ->
            other.start <= e.start && other.end >= e.end && other.end - other.start > e.end - e.start
        } }.sortedWith(compareBy<Entity> { it.start }.thenByDescending { it.end })
    }

    private fun parseDate(raw: String, today: LocalDate): LocalDate? = runCatching {
        if (raw.getOrNull(4) == '-') return@runCatching LocalDate.parse(raw)
        val parts = raw.replace(",", "").lowercase(Locale.ROOT).split(' ')
        val month = months[parts[0]] ?: months[parts[1]] ?: return null
        val day = (if (parts[0].toIntOrNull() != null) parts[0] else parts[1]).toInt()
        val year = parts.getOrNull(2)?.toInt() ?: today.year
        val value = LocalDate.of(year, month, day)
        if (parts.size == 2 && value.isBefore(today)) value.plusYears(1) else value
    }.getOrNull()

    private fun parseTime(raw: String): LocalTime? = runCatching {
        val text = raw.lowercase(Locale.ROOT).replace(" ", "")
        val meridiem = text.takeLast(2).takeIf { it == "am" || it == "pm" }
        val parts = (if (meridiem == null) text else text.dropLast(2)).split(':')
        var hour = parts[0].toInt()
        if (meridiem != null) { require(hour in 1..12); hour = hour % 12 + if (meridiem == "pm") 12 else 0 }
        LocalTime.of(hour, parts.getOrNull(1)?.toInt() ?: 0)
    }.getOrNull()

    companion object {
        private fun normalize(text: String) = text.lowercase(Locale.ROOT).trim()
        fun airports(tsv: String): List<Airport> = tsv.lineSequence().mapNotNull(Airports::parse).toList()
    }
}
