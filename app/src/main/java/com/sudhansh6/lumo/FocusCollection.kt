package com.sudhansh6.lumo

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.*

@Serializable
internal data class FocusPlace(val name: String, val terms: List<String>, val latitude: Double, val longitude: Double, val radiusKm: Int)
internal data class FocusTerms(val phrase: String, val words: List<String>, val aliases: List<String>, val place: FocusPlace?,
                              val explicitAliases: Set<String> = emptySet(), val proposedAliases: Set<String> = emptySet())
internal enum class FocusKind(val label: String) {
    FLIGHT("Flight"), STAY("Stay"), CAR("Car rental"), RESERVATION("Reservation"), PLAN("Calendar"),
    PAGE("Page"), NOTE("Note"), FILE("Download"), MESSAGE("Message"), TODO("To-do"), PHOTO("Photo");
    val booking get() = this in setOf(FLIGHT, STAY, CAR, RESERVATION)
}
internal data class FocusItem(
    val id: String, val kind: FocusKind, val title: String, val text: String = "", val source: String = "", val target: String = "",
    val semantic: Float = 0f, val start: Long? = null, val end: Long? = null, val day: LocalDate? = null,
    val latitude: Double? = null, val longitude: Double? = null, val done: Boolean = false, val departure: Long? = null,
    val score: Float = 0f, val evidence: String = "", val citation: FocusCitation? = null
)
internal data class FocusDates(val start: LocalDate, val end: LocalDate) {
    operator fun contains(day: LocalDate?) = day != null && day in start..end
    fun daysToGo(today: LocalDate): Long = ChronoUnit.DAYS.between(today, start)
}
@Serializable
internal data class FocusTodo(val id: String, val title: String, val done: Boolean = false)
@Serializable
internal data class FocusFeedback(
    val kept: Set<String> = emptySet(), val removed: Set<String> = emptySet(),
    val weights: Map<String, Int> = emptyMap(), val todos: List<FocusTodo> = emptyList(), val checked: Set<String> = emptySet(),
    val files: Set<String> = emptySet(), val profile: FocusProfile? = null, val profileTitle: String? = null,
    val ignoredRelated: Set<String> = emptySet()
)
internal data class FocusModel(
    val focus: Focus, val gathering: Boolean = false, val unavailable: Boolean = false, val dates: FocusDates? = null,
    val items: List<FocusItem> = emptyList(), val maybe: List<FocusItem> = emptyList(), val addedAt: Long = 0L,
    val profile: FocusProfile? = null, val gaps: List<String> = emptyList(), val related: Focus? = null, val manualOnly: Boolean = false,
    /** Local lookup availability and outcome, never a saved result or source excerpt. */
    val localCoverage: String? = null,
) {
    fun summary(today: LocalDate): String = buildList {
        fun count(n: Int, one: String, many: String = "${one}s") { if (n > 0) add("$n ${if (n == 1) one else many}") }
        count(items.count { it.kind.booking }, "booking")
        count(items.count { it.kind == FocusKind.PLAN }, "plan")
        count(items.count { it.kind == FocusKind.PAGE }, "page")
        if (items.none { it.kind == FocusKind.PAGE }) count(items.count { it.kind == FocusKind.NOTE }, "note")
        dates?.daysToGo(today)?.let { days -> if (days > 0) add(if (days == 1L) "1 day to go" else "$days days to go") else if (today in dates) add(if (days == 0L) "Starts today" else "In progress") }
        count(items.count { it.kind == FocusKind.FILE }, "file")
        count(items.count { it.kind == FocusKind.MESSAGE }, "message")
        count(items.count { it.kind == FocusKind.TODO && !it.done }, "to-do")
        count(items.count { it.kind == FocusKind.PHOTO }, "photo")
        if (isEmpty() && maybe.isNotEmpty()) add("${maybe.size} maybe related")
    }.take(4).joinToString(" · ").ifEmpty { when { gathering -> "Gathering what’s related…"; unavailable -> "Couldn’t gather · tap to retry"; manualOnly -> "Refresh to look for related items"; else -> "No related items found" } }
}

internal object FocusCollection {
    const val MATCH = .60f
    const val MAYBE = .40f
    private val words = Regex("[\\p{L}\\p{N}]+")
    private val ignore = setOf("test", "trip", "travel", "project", "focus", "vacation", "holiday", "planning", "plan", "plans", "the", "with", "from", "and", "for", "our", "this", "that", "about", "all", "your", "will", "have", "has", "been", "you", "are", "see", "what", "one", "to", "on", "in", "at", "is", "of", "my")
    private val stopFeedback = ignore + setOf("booking", "booked", "confirmation", "confirmed", "flight", "hotel", "check", "ticket", "page", "note", "download", "reservation", "pending", "received", "sent", "message")
    // These describe kinds of records or places, not the named entity an automatic alias is meant to identify.
    private val genericAlias = stopFeedback + ("a an or by near nearby family friends people going team work event conference meeting workshop " +
        "traveling weekend itinerary itineraries bookings flights hotels stays tickets rentals car cars packing luggage maps photos pictures " +
        "notes pages files messages plans tasks to do dos travel destination airport airports terminal city town downtown park national " +
        "list itinerary reservation transfer schedule rental accommodation transport pass passbook boarding ticket tour guide lodging " +
        "lake river mountain trail road route north south east west arrival departure transportation activities details documents").split(' ')

    // Parts of life, not named things: every journal says "work" or "home", so the word alone finds noise.
    private val broadAreas = setOf("work", "job", "office", "home", "house", "personal", "life", "family", "kids", "health", "fitness",
        "money", "finance", "finances", "school", "study", "friends", "errands", "shopping", "admin", "chores", "side", "hobbies")

    /** A title like "Work" or "Home & family": a Focus gathered from its sources and kept items, never by matching its name. */
    fun broadTitle(title: String): Boolean = titleTerms(title).let { terms ->
        terms.isNotEmpty() && terms.all { term -> listOf(term, term.removeSuffix("s")).any { it in broadAreas || it in genericAlias } }
    }

    fun distinctiveAlias(alias: String, phrase: String): Boolean {
        val parts = alias.split(' ')
        return alias.isNotBlank() && alias != phrase && (parts.size > 1 || alias !in phrase.split(' ')) &&
            parts.any { it.length >= 2 && it.any(Char::isLetter) && it !in genericAlias && it.removeSuffix("s") !in genericAlias }
    }

    private val isoDate = Regex("(?<!\\d)20\\d{2}-\\d{2}-\\d{2}(?!\\d)")
    private val departureTime = Regex("(?i)(?:depart(?:ure|s)?|takeoff)\\s*(?:at|on|:)?\\s*(20\\d{2}-\\d{2}-\\d{2})[ T]+([01]\\d|2[0-3]):([0-5]\\d)\\s*(Z|[+-]\\d{2}:\\d{2})(?![\\d:])")
    private val task = Regex("(?im)^\\s*(?:[-*]\\s+\\[([ xX])]\\s+|todo\\s*:\\s*)([^\\n]{2,160})$")

    fun normalize(text: String): String = words.findAll(text.lowercase(Locale.ROOT)).joinToString(" ") { it.value }
    private fun has(haystack: String, term: String) = " $term " in " $haystack "
    private fun titleTerms(value: String) = normalize(value).split(' ').filter { it.length >= 2 && it !in ignore && it.any(Char::isLetter) }.distinct().take(10)

    fun expand(title: String, places: List<FocusPlace>): FocusTerms {
        val normalized = normalize(title)
        val place = places.sortedByDescending { it.name.length }.firstOrNull { has(normalized, normalize(it.name)) }
        val tokens = titleTerms(title)
        // Drop framing at the edges, not connecting words inside a name (e.g. “Dinner with Asha”).
        val parts = normalized.split(' ')
        val phrase = place?.name?.let(::normalize) ?: if (tokens.isEmpty()) "" else
            parts.subList(parts.indexOf(tokens.first()), parts.lastIndexOf(tokens.last()) + 1).joinToString(" ")
        return FocusTerms(phrase, tokens, place?.terms.orEmpty().map(::normalize).distinct(), place)
    }

    fun classify(base: FocusKind, meaning: String?): FocusKind =
        FocusKind.entries.firstOrNull { it.name.equals(meaning, true) } ?: base

    fun dated(item: FocusItem, zone: ZoneId): FocusItem {
        if (!(item.kind.booking || item.kind == FocusKind.PLAN)) return item
        val text = "${item.title} ${item.text}"
        val dates = isoDate.findAll(text).mapNotNull { runCatching { LocalDate.parse(it.value) }.getOrNull() }.distinct().take(3).toList()
        val start = item.start ?: dates.firstOrNull()?.atStartOfDay(zone)?.toInstant()?.toEpochMilli()
        val end = item.end ?: dates.getOrNull(1)?.takeIf { it > dates[0] }?.let {
            (if (item.kind == FocusKind.STAY) it else it.plusDays(1)).atStartOfDay(zone).toInstant().toEpochMilli()
        }
        val departure = if (item.kind != FocusKind.FLIGHT) null else item.departure ?: departureTime.find(text)?.destructured?.let { (d, h, m, offset) ->
            runCatching { Instant.from(java.time.OffsetDateTime.parse("${d}T$h:$m:00$offset")).toEpochMilli() }.getOrNull()
        }
        return item.copy(start = departure ?: start, end = end, departure = departure)
    }

    fun range(title: String, candidates: List<FocusItem>, now: ZonedDateTime): FocusDates? {
        fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(now.zone).toLocalDate()
        val inTitle = isoDate.findAll(title).mapNotNull { runCatching { LocalDate.parse(it.value) }.getOrNull() }.distinct().take(2).sorted().toList()
        if (inTitle.isNotEmpty()) return FocusDates(inTitle.first(), inTitle.last().takeIf { ChronoUnit.DAYS.between(inTitle.first(), it) <= 45 } ?: inTitle.first())
        val timed = candidates.filter { (it.kind.booking || it.kind == FocusKind.PLAN) && it.start != null }
        fun firstDay(item: FocusItem) = item.day ?: day(requireNotNull(item.start))
        val anchors = timed.filter { candidate ->
            candidate.score >= .66f || candidate.kind.booking && candidate.score >= MATCH && timed.any { other ->
                other.id != candidate.id && other.kind.booking && other.score >= MATCH &&
                    kotlin.math.abs(ChronoUnit.DAYS.between(firstDay(candidate), firstDay(other))) <= 10
            }
        }
        val first = anchors.map(::firstDay).distinct().let { ds -> ds.filter { it >= now.toLocalDate().minusDays(2) }.minOrNull() ?: ds.maxOrNull() } ?: return null
        val end = anchors.filter { firstDay(it) in first..first.plusDays(21) }
            .map { item -> item.end?.let { maxOf(firstDay(item), day(it - 1)) } ?: firstDay(item) }
            .filter { it <= first.plusDays(45) }.maxOrNull() ?: first
        return FocusDates(first, end)
    }

    fun score(item: FocusItem, terms: FocusTerms, dates: FocusDates?, feedback: FocusFeedback): FocusItem? {
        if (item.id in feedback.removed) return null
        if (item.id in feedback.kept || item.source == "own") return item.copy(score = 1f, evidence = if (item.source == "own") "Added by you" else "Kept by you")
        if (item.citation?.item?.supportingSource != null) return item.copy(score = MAYBE, evidence = "Shares a reference with another source")
        if (item.kind == FocusKind.PHOTO) {
            if (dates == null || item.day !in dates) return null
            val place = terms.place
            val near = if (place != null && item.latitude != null && item.longitude != null) {
                distanceKm(place.latitude, place.longitude, item.latitude, item.longitude) <= place.radiusKm
            } else null
            return when {
                near == true -> item.copy(score = .82f, evidence = "Trip dates and nearby")
                near == null && feedback.profile?.requestsPhotos() == true -> item.copy(score = .46f, evidence = "Photo from the focus dates")
                else -> null
            }
        }
        val title = normalize(item.title)
        val body = normalize(item.text)
        val whole = "$title $body"
        fun names(term: String) = has(title, term) || has(body, term)
        val fullTitle = terms.phrase.isNotBlank() && has(title, terms.phrase)
        val primary = terms.phrase.isNotBlank() && names(terms.phrase)
        val original = "${item.title} ${item.text}"
        val aliases = terms.aliases.filter { alias ->
            distinctiveAlias(alias, terms.phrase) && when {
                alias in terms.explicitAliases -> names(alias)
                alias.length == 3 && alias.all(Char::isLetter) -> item.kind.booking && Regex("\\b${alias.uppercase(Locale.ROOT)}\\b").containsMatchIn(original)
                else -> alias.length >= 4 && names(alias)
            }
        }
        // Timing, individual words, feedback on similar rows and embeddings can rank grounded evidence, not nominate a Maybe.
        if (!primary && aliases.isEmpty()) return null
        val temporalDay = item.day ?: item.start?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate() }
        val dated = dates != null && temporalDay in dates
        // A suggested profile name alone is not a relationship. Keep nominations that independently agree
        // on two names, or pair a named booking with matching dates or a distinctive multi-word name.
        if (!primary && aliases.all(terms.proposedAliases::contains) && aliases.size == 1 &&
            !(item.kind.booking && (dated || ' ' in aliases.single()))) return null
        val lexical = when {
            fullTitle -> .94f
            primary -> .86f
            aliases.any(terms.explicitAliases::contains) -> .84f
            item.kind.booking -> when { dated || aliases.size > 1 -> .74f; dates != null && temporalDay != null -> .49f; else -> .63f }
            aliases.size > 1 || dated -> .64f
            else -> .49f
        }
        val semantic = item.semantic.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 0f
        val semanticScore = when { semantic >= .78f -> .65f + (semantic - .78f) * .8f; semantic >= .47f -> .40f + (semantic - .47f) * .65f; else -> 0f }
        val learned = feedback.weights.filterKeys { has(whole, it) }.values.sum().coerceIn(-6, 6) * .05f
        if (dates != null && temporalDay != null && !dated && item.kind.booking && !primary) {
            return item.copy(score = minOf(max(lexical, semanticScore), .49f), evidence = "Outside the focus dates")
                .takeIf { it.score >= MAYBE }
        }
        val basis = max(lexical, semanticScore)
        val score = (basis + learned + if (dated) .07f else 0f).coerceIn(0f, 1f)
        val final = if (lexical >= MATCH || learned >= .10f) score else minOf(score, MATCH - .01f)
        if (final < MAYBE) return null
        return item.copy(score = final, evidence = if (primary) "Matches focus title" else "Matches what it includes")
    }

    fun rank(items: List<FocusItem>, terms: FocusTerms, dates: FocusDates?, feedback: FocusFeedback): List<FocusItem> =
        items.distinctBy { it.id }.mapNotNull { score(it, terms, dates, feedback) }
            .sortedWith(compareByDescending<FocusItem> { it.score }.thenBy { it.start ?: Long.MAX_VALUE }.thenBy { it.id })

    fun vote(feedback: FocusFeedback, item: FocusItem, terms: FocusTerms, keep: Boolean): FocusFeedback {
        if (keep && item.id in feedback.kept || !keep && item.id in feedback.removed) return feedback
        val features = normalize(item.title).split(' ').filter { token -> token.length >= 4 && token.any(Char::isLetter) && token !in stopFeedback && token !in terms.words }
            .distinct().take(5)
        val weights = feedback.weights.toMutableMap()
        for (term in features) {
            val prior = when (item.id) { in feedback.kept -> 1; in feedback.removed -> -1; else -> 0 }
            val next = ((weights[term] ?: 0) - prior + if (keep) 1 else -1).coerceIn(-3, 3)
            if (next == 0) weights.remove(term) else weights[term] = next
        }
        return feedback.copy(kept = ((feedback.kept - item.id) + if (keep) setOf(item.id) else emptySet()).takeLastSet(256),
            removed = ((feedback.removed - item.id) + if (keep) emptySet() else setOf(item.id)).takeLastSet(256),
            weights = weights.entries.toList().takeLast(48).associate { it.toPair() })
    }

    fun tasks(parent: FocusItem): List<FocusItem> = task.findAll(parent.text).take(12).map { match ->
        val (checked, title) = match.destructured
        val name = title.trim()
        FocusItem("task:${parent.id}:${normalize(name)}", FocusKind.TODO, name, source = parent.source, target = parent.target, done = checked.equals("x", true),
            score = parent.score, evidence = "From ${parent.kind.label.lowercase(Locale.ROOT)}")
    }.toList()

    fun attached(previous: FocusModel?, visible: List<FocusItem>, eventDriven: Boolean): Boolean =
        eventDriven && previous != null && !previous.gathering && !previous.unavailable && visible.any { item -> item.source != "own" && previous.items.none { it.id == item.id } }

    private fun distanceKm(a: Double, b: Double, c: Double, d: Double): Double {
        val p = Math.toRadians(c - a); val q = Math.toRadians(d - b)
        val h = sin(p / 2).pow(2) + cos(Math.toRadians(a)) * cos(Math.toRadians(c)) * sin(q / 2).pow(2)
        return 6371 * 2 * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    private fun Set<String>.takeLastSet(n: Int) = toList().takeLast(n).toSet()
}
