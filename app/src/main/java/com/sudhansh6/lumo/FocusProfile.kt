package com.sudhansh6.lumo

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Serializable
internal enum class FocusProfileKind { TRIP, PROJECT, EVENT, PERSON }

@Serializable
internal data class FocusProfile(
    val kind: FocusProfileKind,
    val entities: List<String>,
    val includes: List<String>,
    val start: String? = null,
    val end: String? = null,
    val edited: Boolean = false,
    val description: String? = null,
    // Names extracted from this collection's strong local rows, not suggestions returned by a provider.
    @kotlinx.serialization.Transient val groundedEntities: List<String> = emptyList()
) {
    fun dates(): FocusDates? {
        val from = start?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
        val until = end?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: from
        return FocusDates(from, until).takeIf { until in from..from.plusDays(45) }
    }

    fun terms(base: FocusTerms): FocusTerms {
        val aliases = (if (edited) entities + includes else entities).map(FocusCollection::normalize).distinct()
            .filter { FocusCollection.distinctiveAlias(it, base.phrase) }.take(20)
        val known = (base.aliases + groundedEntities).mapTo(mutableSetOf(), FocusCollection::normalize)
        return base.copy(aliases = aliases, explicitAliases = if (edited) aliases.toSet() else emptySet(),
            proposedAliases = if (edited) emptySet() else aliases.toSet() - known)
    }

    /** Widen canonical lookup only for locally grounded names or positive, user-entered Includes. */
    fun sharedAliases(base: FocusTerms): List<String> = (if (edited) entities + includes else base.aliases + groundedEntities)
        .map(FocusCollection::normalize).distinct().filter { FocusCollection.distinctiveAlias(it, base.phrase) && it.length >= 3 }.take(4)

    fun requestsPhotos() = edited && (entities + includes).any { FocusCollection.normalize(it) in setOf("photos", "pictures") }

    fun includesLine(): String = description?.replace(Regex("\\s+"), " ")?.take(120)
        ?: (entities.take(3) + includes.take(2)).distinct().joinToString(", ")

    fun editText() = description ?: (entities + includes).distinct().joinToString(", ")

    fun retrievalQuery(title: String) = (listOfNotNull(title, description?.takeIf { it.isNotBlank() }) + entities.take(8))
        .distinct().joinToString(" · ")

    fun editedFrom(input: String): FocusProfile? {
        val values = FocusProfiles.bounded(input.split(',', ';', '\n').map { clause ->
            clause.trim().replace(Regex("(?i)^(?:and |(?:collect|include) (?:anything from )?(?:the )?)"), "").trimEnd('.')
        }.filterNot { it.contains(Regex("(?i)\\b(?:not|no|except|excluding|without)\\b")) })
        if (values.isEmpty()) return null
        val categories = includes.map(FocusCollection::normalize).toSet()
        return copy(entities = values.filterNot { FocusCollection.normalize(it) in categories },
            includes = values.filter { FocusCollection.normalize(it) in categories }, edited = true)
    }
}

internal object FocusProfiles {
    private val date = Regex("""\b20\d{2}-\d{2}-\d{2}\b""")
    private val intentWords = setOf("trip", "travel", "vacation", "holiday", "focus", "my", "our", "the", "to", "in", "and", "test")
    private val placeField = Regex("""(?im)^(?:destination|place|also visiting|nearby|airport|arrival airport|where)\s*[:–-]\s*([^\n]{2,140})""")
    private val routeField = Regex("""\b([A-Z]{3})\s*(?:→|->|–|—|to)\s*([A-Z]{3})\b""")
    private val cleanEntity = Regex("""[\p{L}\p{N}][\p{L}\p{N} .&’'-]{1,64}""")

    fun local(title: String, terms: FocusTerms): FocusProfile {
        val kind = FocusProfileKind.PROJECT // A title is not a semantic classifier. The agent can refine the saved profile.
        val fields = date.findAll(title).map { it.value }.take(2).toList()
        val entities = bounded(listOfNotNull(terms.place?.name) + terms.place?.terms.orEmpty() + if (terms.place == null) listOf(terms.phrase) else emptyList())
        val includes = when (kind) {
            FocusProfileKind.TRIP -> listOf("flights", "hotels", "car rentals", "tickets", "packing", "people going")
            FocusProfileKind.PROJECT -> listOf("plans", "notes", "people", "to-dos")
            FocusProfileKind.EVENT -> listOf("plans", "tickets", "people", "to-dos")
            FocusProfileKind.PERSON -> listOf("messages", "plans", "notes")
        }
        return FocusProfile(kind, entities, includes, fields.firstOrNull(), fields.getOrNull(1))
    }

    fun local(focus: Focus, terms: FocusTerms): FocusProfile {
        val base = local(focus.title, terms)
        val trip = focus.tripScope?.takeIf { it.dates() != null } ?: return base
        // The reviewed destination is displayed as metadata, not used as a broad cross-trip alias.
        return base.copy(kind = FocusProfileKind.TRIP, start = trip.start, end = trip.end,
            includes = listOf("flights", "hotels", "car rentals", "tickets", "packing", "people going"))
    }

    /** A new title recalculates kind/dates but does not overwrite a person's Includes edit. */
    fun current(title: String, local: FocusProfile, feedback: FocusFeedback): FocusProfile {
        val saved = feedback.profile ?: return local
        if (feedback.profileTitle == title) return saved
        return if (saved.edited) local.copy(entities = saved.entities, includes = saved.includes, edited = true, description = saved.description) else local
    }

    fun bounded(values: List<String>): List<String> = values.map(String::trim).filter(cleanEntity::matches)
        .distinctBy(FocusCollection::normalize).take(20)

    fun sameIntent(a: String, b: String): Boolean {
        fun key(title: String): String = FocusCollection.normalize(date.replace(title, " ")).split(' ')
            .filterNot(intentWords::contains).joinToString(" ")
        val left = key(a)
        return left.isNotBlank() && left == key(b) && date.findAll(a).map { it.value }.toList() == date.findAll(b).map { it.value }.toList()
    }

    /** On device, learn named locations only from a strongly related, source-backed record. */
    fun expandFromEvidence(profile: FocusProfile, rows: List<FocusItem>): FocusProfile {
        if (profile.edited) return profile
        val entities = buildList {
            rows.asSequence().filter { it.citation == null && it.score >= .74f && (it.kind.booking || it.source in setOf("calendar", "notes", "note")) }
                .take(8).forEach { row ->
                    val text = "${row.title}\n${row.text}"
                    placeField.findAll(text).forEach { field -> addAll(field.groupValues[1].split(',', ';').map { it.trim().trimEnd('.') }) }
                    if (row.kind == FocusKind.FLIGHT) routeField.findAll(text).forEach { route -> addAll(route.groupValues.drop(1)) }
                }
        }
        return profile.copy(entities = bounded(profile.entities + entities), groundedEntities = bounded(profile.groundedEntities + entities))
    }

    fun meaningDuplicate(a: FocusModel, b: FocusModel, similarity: Float): Boolean {
        if (a.focus.id == b.focus.id || a.profile?.kind != b.profile?.kind) return false
        if (sameIntent(a.focus.title, b.focus.title)) return true
        if (similarity < .96f || a.dates != b.dates) return false
        val aWords = FocusCollection.normalize(a.focus.title).split(' ').filterNot(intentWords::contains).toSet()
        val bWords = FocusCollection.normalize(b.focus.title).split(' ').filterNot(intentWords::contains).toSet()
        return aWords.isNotEmpty() && bWords.isNotEmpty() && aWords.intersect(bWords).size * 2 >= aWords.union(bWords).size
    }

    fun related(a: FocusModel, b: FocusModel): Boolean {
        if (a.focus.id == b.focus.id || a.profile?.kind != FocusProfileKind.TRIP || b.profile?.kind != FocusProfileKind.TRIP) return false
        val x = a.dates ?: return false
        val y = b.dates ?: return false
        if (x.start > y.end || y.start > x.end) return false
        val places = a.profile.entities.map(FocusCollection::normalize).filter { it.length > 3 }.toSet()
        return b.profile.entities.any { FocusCollection.normalize(it) in places }
    }

    fun merge(a: FocusFeedback, b: FocusFeedback, left: FocusModel, right: FocusModel): FocusFeedback {
        val profile = left.profile ?: local(left.focus.title, FocusCollection.expand(left.focus.title, emptyList()))
        val other = right.profile ?: local(right.focus.title, FocusCollection.expand(right.focus.title, emptyList()))
        val dates = listOfNotNull(left.dates, right.dates)
        val start = dates.minOfOrNull { it.start }
        val end = start?.let { from -> dates.maxOf { it.end }.takeIf { it <= from.plusDays(45) } }
        val mergedDates = if (end != null) FocusDates(requireNotNull(start), end) else left.dates
        return a.copy(kept = (a.kept + b.kept) - a.removed, removed = (a.removed + b.removed) - a.kept,
            weights = (b.weights + a.weights).entries.take(96).associate { it.toPair() },
            todos = (a.todos + b.todos).distinctBy { FocusCollection.normalize(it.title) }.take(60),
            checked = (a.checked + b.checked).take(100).toSet(), files = (a.files + b.files).take(20).toSet(),
            profile = profile.copy(entities = bounded(profile.entities + other.entities), includes = bounded(profile.includes + other.includes),
                start = mergedDates?.start?.toString(), end = mergedDates?.end?.toString(), edited = true,
                description = listOfNotNull(profile.description, other.description).filter(String::isNotBlank).distinct()
                    .joinToString("\n").take(FocusField.INCLUDES.limit).ifBlank { null }), profileTitle = left.focus.title)
    }

    fun gaps(profile: FocusProfile?, dates: FocusDates?, rows: List<FocusItem>, zone: ZoneId): List<String> {
        if (profile?.kind != FocusProfileKind.TRIP || dates == null || dates.start >= dates.end) return emptyList()
        fun day(row: FocusItem) = row.day ?: row.start?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
        val reservations = rows.filter { it.kind.booking }
        if (reservations.isEmpty() && profile.dates() == null) return emptyList()
        val flights = reservations.filter { it.kind == FocusKind.FLIGHT }
        val hotels = reservations.filter { it.kind == FocusKind.STAY }
        return buildList {
            if (flights.any { day(it) == dates.start } && flights.none { day(it)?.let { d -> d >= dates.end } == true }) add("No return flight found")
            // Only flag an uncovered night when every known stay has enough dates to check coverage.
            if (hotels.all { day(it) != null && it.end != null }) {
                val firstGap = generateSequence(dates.start) { it.plusDays(1) }.takeWhile { it < dates.end }
                    .firstOrNull { night -> hotels.none { h -> night >= requireNotNull(day(h)) && night < Instant.ofEpochMilli(requireNotNull(h.end)).atZone(zone).toLocalDate() } }
                if (firstGap != null) add("No hotel found for ${firstGap.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()))}")
            }
        }
    }
}
