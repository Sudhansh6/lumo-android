package com.sudhansh6.lumo

import java.net.URLEncoder
import java.util.Locale

/** Local plan_trip arguments. They come only from the current user turn or its one outstanding place question. */
internal data class AskTrip(val destination: String, val origin: String? = null, val compareFares: Boolean = true)

internal object AskTravel {
    private const val PLACE_REPLY = "Enter an address or coordinates, or type Cancel."
    // A vehicle category is not a destination. Match whole values, not words inside place names.
    private val vehicleKind = Regex("(?i)(?:(?:a|an|any|some|the)\\s+)?(?:cabs?|taxis?|rides?|ride[- ]?shares?)")
    internal fun missingRideDestination(value: String): Boolean {
        val words = value.trim().trimEnd('.', '!', '?', ',', ';', ':').trimEnd()
        return words.isBlank() || vehicleKind.matches(words)
    }

    data class Question(val trip: AskTrip, val pickup: Boolean, val text: String)

    sealed interface Clarification {
        data class Continue(val trip: AskTrip) : Clarification
        data object Cancel : Clarification
    }

    /** Accept only a bare reply to the active place prompt, not links, example text, or another question. */
    fun clarify(pending: Question, text: String): Clarification? {
        val raw = text.trim()
        if (raw.equals("cancel", ignoreCase = true)) return Clarification.Cancel
        if (raw.length > 120 || raw.startsWith(TestData.TEST_PREFIX) ||
            raw.any { it.isISOControl() } || '?' in raw) return null
        val place = AskLocal.cleanPlace(raw) ?: return null
        if (place.none(Char::isLetterOrDigit)) return null
        if (!pending.pickup && pending.trip.compareFares && missingRideDestination(place))
            return Clarification.Continue(pending.trip.copy(destination = ""))
        return Clarification.Continue(if (pending.pickup) pending.trip.copy(origin = place) else pending.trip.copy(destination = place))
    }

    sealed interface Match { data class One(val place: RidePlace) : Match; data object Many : Match; data object Missing : Match }
    sealed interface Plan { data class Clarify(val question: Question) : Plan
        data class Route(val trip: AskTrip, val pickup: LatLng?, val drop: RidePlace?) : Plan {
            // Maps remains usable by name, but a follow-up can correct the unverified pin alone.
            val correction get() = when {
                drop == null -> Question(trip, false, "I couldn’t verify the destination. $PLACE_REPLY")
                pickup == null -> Question(trip, true, "I couldn’t verify the pickup. $PLACE_REPLY")
                else -> null
            }
            val pickupLabel get() = trip.origin ?: "Recent phone location"
            val url: String get() {
                val start = pickup?.let { "${it.lat},${it.lng}" } ?: trip.origin.orEmpty()
                fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
                return "https://www.google.com/maps/dir/?api=1&travelmode=driving&origin=${enc(start)}&destination=${enc(drop?.let { "${it.at.lat},${it.at.lng}" } ?: trip.destination)}"
            }
        }
    }

    /** No physical-location guess: an explicit pickup never consults the phone, even if geocoding fails. */
    fun plan(trip: AskTrip, fix: () -> LatLng?, resolve: (String, LatLng?) -> Match): Plan {
        fun ask(pickup: Boolean, text: String) = Plan.Clarify(Question(trip, pickup, text))
        if (trip.destination.isBlank() || trip.compareFares && missingRideDestination(trip.destination))
            return Plan.Clarify(Question(trip.copy(destination = ""), false, "Where are you going? $PLACE_REPLY"))
        val origin = trip.origin
        val pickup = if (origin == null) fix() ?: return ask(true, "Where are you starting from for the trip to ${trip.destination}? $PLACE_REPLY") else when (val m = resolve(origin, null)) {
            Match.Many -> return ask(true, "Which $origin is your pickup? Add the area or city, or type Cancel.")
            Match.Missing -> null
            is Match.One -> m.place.at
        }
        val drop = when (val m = resolve(trip.destination, pickup)) {
            Match.Many -> return ask(false, "Which ${trip.destination} do you mean? Add the area or city, or type Cancel.")
            Match.Missing -> null // Use the user's words in Maps, never a guessed pin or distance.
            is Match.One -> m.place
        }
        return Plan.Route(trip, pickup, drop)
    }
}

/** Rank one like-for-like class only. Unknown products, ranges and ambiguous currency symbols stay unranked. */
internal object RidePrices {
    const val FRESH_MS = 5 * 60_000L
    fun fresh(live: RideFare.Live, now: Long) = now - live.atMillis in 0 until FRESH_MS && live.quotes.isNotEmpty()
    private val amount = Regex("(?i)^(₹|INR|USD|US\\$|\\$|EUR|€|GBP|£|CAD|AUD)\\s*([0-9]+(?:,[0-9]{2,3})*(?:\\.[0-9]{1,2})?)$")
    private fun key(service: String, quote: RideQuote): String? {
        val match = amount.matchEntire(quote.price.trim()) ?: return null
        if (match.groupValues[2].replace(",", "").toDoubleOrNull() != quote.amount || quote.amount <= 0) return null
        val code = quote.currency?.uppercase(Locale.ROOT)
        val currency = when (val s = match.groupValues[1].uppercase(Locale.ROOT)) {
            "₹" -> "INR"; "US$" -> "USD"; "€" -> "EUR"; "£" -> "GBP"; "$" -> code?.takeIf { it in setOf("USD", "CAD", "AUD") } ?: return null; else -> s
        }
        if (code != null && currency != code) return null
        val product = quote.product.trim().lowercase(Locale.ROOT)
        // Only services whose products rides.json maps can be compared; generic names map the same everywhere.
        val products = Rides.services.firstOrNull { it.id == service }?.products.orEmpty().takeIf { it.isNotEmpty() } ?: return null
        val category = when {
            product == "auto" || product == "$service auto" -> "auto"
            product in setOf("standard", "economy") -> "standard car"
            else -> products[product] ?: return null
        }
        return "$category · $currency"
    }
    data class Comparison(val category: String, val offers: Map<String, RideQuote>)
    fun compare(live: Map<String, RideFare.Live>, now: Long): Comparison? {
        val groups = linkedMapOf<String, MutableMap<String, RideQuote>>()
        for ((id, fare) in live) if (fresh(fare, now)) for (q in fare.quotes) {
            val group = groups.getOrPut(key(id, q) ?: continue) { linkedMapOf() }
            if (q.amount < (group[id]?.amount ?: Double.POSITIVE_INFINITY)) group[id] = q
        }
        return groups.filterValues { it.size >= 2 }.entries.sortedWith(compareByDescending<Map.Entry<String, Map<String, RideQuote>>> { it.value.size }
            .thenByDescending { it.key.startsWith("standard car") }.thenBy { it.key }).firstOrNull()?.let { Comparison(it.key, it.value) }
    }
}
