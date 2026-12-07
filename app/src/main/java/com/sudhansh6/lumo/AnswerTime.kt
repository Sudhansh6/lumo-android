package com.sudhansh6.lumo

import android.icu.text.TimeZoneNames
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** City names come only from IANA zone IDs and the OS's localized exemplar locations. */
internal object AnswerTime {
    private val zones = ZoneId.getAvailableZoneIds().sorted()
    private fun key(value: String) = value.trim().replace('_', ' ').lowercase(Locale.ROOT)
    private val names = zones.associateBy(::key)
    private val cities = zones.groupBy { key(it.substringAfterLast('/')) }
    @Volatile private var locations: Pair<Locale, Map<String, List<String>>>? = null

    /** Warm the localized OS names off main before evaluating bar queries; refresh after a language change. */
    fun prepare() {
        val locale = Locale.getDefault()
        if (locations?.first == locale) return
        val source = TimeZoneNames.getInstance(locale)
        val localized = zones.mapNotNull { id -> source.getExemplarLocationName(id)?.let { key(it) to id } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, ids) -> ids.distinctBy { ZoneId.of(it).rules } }
        locations = locale to localized
    }
    fun zone(value: String): ZoneId? {
        val k = key(value)
        val localized = locations?.takeIf { it.first == Locale.getDefault() }?.second
        val id = names[k] ?: cities[k]?.singleOrNull() ?: localized?.get(k)?.singleOrNull()
        if (id != null) return ZoneId.of(id)
        return try { ZoneId.of(value.trim().uppercase(Locale.ROOT)) } catch (_: DateTimeException) { null }
    }
    fun time(zone: ZoneId, now: Instant): String = now.atZone(zone).format(DateTimeFormatter.ofPattern("EEE, d MMM · HH:mm", Locale.getDefault()))
    fun offset(zone: ZoneId, now: Instant): String = "UTC${zone.rules.getOffset(now).id.let { if (it == "Z") "+00:00" else it }}"
    fun difference(from: ZoneId, to: ZoneId, now: Instant): Int =
        to.rules.getOffset(now).totalSeconds - from.rules.getOffset(now).totalSeconds
    fun differenceText(from: ZoneId, to: ZoneId, now: Instant): String {
        val seconds = difference(from, to, now)
        if (seconds == 0) return "Same time"
        val minutes = kotlin.math.abs(seconds) / 60
        val amount = listOfNotNull((minutes / 60).takeIf { it > 0 }?.let { "$it h" }, (minutes % 60).takeIf { it > 0 }?.let { "$it min" }).joinToString(" ")
        return "$amount ${if (seconds > 0) "ahead" else "behind"}"
    }
}
