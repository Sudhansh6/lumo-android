package com.sudhansh6.lumo

import android.content.Context
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * A typed card's button (PATTERNS §1c). Either a generic link the installed app or the browser opens
 * ([uri]: https App Link or geo:), or an in-Lumo action handled by the GenUI bridge ([action] + [id]).
 * Started only by the user's tap; Lumo never opens an app itself (U21).
 */
data class CardCta(val label: String, val uri: String = "", val action: String = "", val id: String = "", val primary: Boolean = false)

/**
 * Brain.ai-style typed cards: a ticket and its next action in one object. Every field comes from real
 * on-phone data (notifications, calendar, notes, the user's own words); a field that isn't known is
 * null and is not drawn. [source] is the provenance line ("From a Test Air notification").
 */
sealed interface TypedCard {
    val source: String

    data class Flight(
        val fromLine: String, val toLine: String,
        val departs: String? = null, val arrives: String? = null,
        val fromCode: String? = null, val toCode: String? = null,
        val terminal: String? = null, val gate: String? = null, val flightNo: String? = null,
        val leaveBy: String? = null, val ride: CardCta? = null, override val source: String = "",
        val day: String? = null, val open: CardCta? = null, val airportRides: RideCompare? = null
    ) : TypedCard

    data class TripRow(val time: String, val title: String, val detail: String = "")
    data class Trip(val title: String, val dayLine: String, val rows: List<TripRow>, override val source: String = "") : TypedCard

    data class ScheduleConflict(val rows: List<TripRow>, val overlap: String, val review: CardCta, override val source: String = "From Calendar") : TypedCard

    data class Ride(val pickup: String, val drop: String, val leaveBy: String? = null, val ctas: List<CardCta>, override val source: String = "") : TypedCard

    data class Product(val title: String, val price: String? = null, val store: String? = null, val ctas: List<CardCta> = emptyList(), val follow: String = title)
    data class ProductGrid(val title: String, val items: List<Product>, override val source: String = "") : TypedCard
    data class ProductSheet(val item: Product, override val source: String = "") : TypedCard

    data class Restaurant(
        val name: String, val cuisine: String? = null, val distance: String? = null, val address: String? = null,
        val ctas: List<CardCta>, override val source: String = "", val deal: String? = null
    ) : TypedCard

    data class Package(val title: String, val carrier: String? = null, val steps: List<String>, val current: Int, val ctas: List<CardCta>,
        override val source: String = "", val detail: String? = null) : TypedCard

    data class Bill(val title: String, val due: String, val open: CardCta, override val source: String) : TypedCard

    data class Done(val title: String, val detail: String? = null, val pill: CardCta, override val source: String = "") : TypedCard

    /**
     * Flow 1 (FLOWS.md): one row per installed ride app, cheapest live fare first. [fare] is only ever a live quote from the
     * service's own signed-in page; [detail] says where it came from, or "Sign in to see fares" with [signIn].
     */
    data class RideRow(val app: String, val fare: String?, val detail: String, val also: String?, val cheapest: Boolean, val book: CardCta,
        val signIn: CardCta? = null)
    /** [place] is the resolved destination the user can change inline; [query] is the words it was resolved from (the change's key). */
    data class RideCompare(
        val header: String, val place: String, val query: String, val rows: List<RideRow>, val primary: CardCta?, val note: String?,
        val footer: String?, val about: String, override val source: String = "", val resolved: Boolean = false,
        val comparison: String? = null, val awaitingQuotes: Boolean = false, val expiresAt: Long? = null,
        /** Non-null for a local Ask result. AskSession refreshes that exact trip, not the phone's next pickup. */
        val route: CardCta? = null
    ) : TypedCard
}

/** Fields a pure parser reads from one piece of real text (a notification, event or note). */
internal data class Evidence(val title: String, val body: String, val app: String = "", val notificationKey: String? = null, val atMillis: Long? = null)

/**
 * Ask's typed cards (docs/SPEC.md). The user's own words pick what they asked about (flight, package, …); the card's
 * kind for a notification comes only from B·2's understanding (HomeTriage, confidence ≥ 0.7), never from these rules.
 * The rules only parse entities (gate, terminal, times, item) from text the understanding step already read, plus the
 * user's own calendar (trip, a meal booking) and words ("buy …"). No understanding step → no notification-derived card.
 */
enum class NotificationTier { HOME_NOW, HOME_LATER, INBOX }
data class NotificationReading(val tier: NotificationTier, val confidence: Float, val card: TypedCard? = null,
    val summary: String = "", val orderKey: String? = null)

internal object TypedCardRules {
    fun readings(items: List<LumoNotificationItem>, now: ZonedDateTime = ZonedDateTime.now(),
                 decisions: Map<String, Decision> = emptyMap()): Map<String, NotificationReading>? = items.mapNotNull { item ->
        val decision = decisions[item.key]
        val confidence = decision?.answers?.values?.maxOfOrNull { it.confidence }?.toFloat() ?: return@mapNotNull null
        val reading = classifiedFlight(item, now, decision)?.let { NotificationReading(NotificationTier.HOME_NOW, confidence, it) }
            ?: classifiedOrder(item, now, decision) ?: classifiedBill(item, now, decision)?.let { NotificationReading(NotificationTier.HOME_NOW, confidence, it) }
        reading?.let { item.key to it }
    }.toMap().takeIf { it.isNotEmpty() }

    internal fun onlyItsOwnNotification(card: TypedCard, key: String): TypedCard? {
        fun own(cta: CardCta) = cta.action == "notification.open" && cta.id == key && cta.uri.isEmpty()
        return when (card) {
            is TypedCard.Flight -> card.copy(ride = null, airportRides = null, open = card.open?.takeIf(::own))
            is TypedCard.Package -> card.copy(ctas = card.ctas.filter(::own))
            is TypedCard.Bill -> card.takeIf { own(it.open) }
            is TypedCard.Trip -> card
            else -> null
        }
    }

    enum class Kind { FLIGHT, TRIP, PACKAGE, BILL, PRODUCT, RESTAURANT }

    private val flightWords = Regex("""\b(flight|flights|boarding|plane|pnr|fly|flying)\b""", RegexOption.IGNORE_CASE)
    private val tripWords = Regex("""\b(trip|itinerary|vacation|holiday|travel plans?)\b""", RegexOption.IGNORE_CASE)
    private val packageWords = Regex("""\b(package|parcel|delivery|deliveries|shipment|shipped|tracking|track|where is my order|order status)\b""", RegexOption.IGNORE_CASE)
    private val productWords = Regex("""\b(buy|shop|shopping|price of|orders?|amazon|flipkart)\b""", RegexOption.IGNORE_CASE)
    private val restaurantWords = Regex("""\b(restaurants?|dinner|lunch|brunch|breakfast|eat|food|zomato|swiggy|cafe|reservation)\b""", RegexOption.IGNORE_CASE)

    private val askBills = Regex("""^(?:(?:show|check)(?: me)? (?:my )?(?:upcoming |due )?bills(?: due)?|what bills (?:are )?due|which bills are due|my bills)[?.!]?$""", RegexOption.IGNORE_CASE)

    fun kind(text: String): Kind? = when {
        askBills.matches(text.trim()) -> Kind.BILL
        flightWords.containsMatchIn(text) -> Kind.FLIGHT
        tripWords.containsMatchIn(text) -> Kind.TRIP
        packageWords.containsMatchIn(text) -> Kind.PACKAGE
        restaurantWords.containsMatchIn(text) -> Kind.RESTAURANT
        productWords.containsMatchIn(text) -> Kind.PRODUCT
        else -> null
    }

    // ---- Android-side gathering (IO thread) -------------------------------------------------

    fun build(context: Context, text: String, now: ZonedDateTime = ZonedDateTime.now()): TypedCard? {
        val decisions = MemoryStore.skillState(context).decisions
        val notices = notifications(context)
        val readings = readings(notices, now, decisions)
        return when (kind(text)) {
            Kind.FLIGHT -> {
                understood(Kind.FLIGHT, notices, now, readings)
            }
            Kind.PACKAGE, Kind.BILL -> understood(kind(text)!!, notices, now, readings)
            Kind.TRIP -> understood(Kind.TRIP, notices, now, readings) ?: trip(context, now)
            Kind.RESTAURANT -> restaurantEvidence(context, now).firstNotNullOfOrNull { restaurant(context, it) }
            Kind.PRODUCT -> products(text)
            null -> null
        }
    }

    /** The live notifications Home also sees (test data only when its debug switch is on), newest first. */
    private fun notifications(context: Context): List<LumoNotificationItem> =
        TestData.notifications(LumoNotificationListener.classifiedFeedItems(), TestData.shown(context))
            .filter { it.packageName != context.packageName }.sortedByDescending { it.postTime }

    /**
     * The newest notification B·2's understanding read as [kind] (confidence ≥ 0.7), with entities the reading lacks
     * parsed from that notification's own text. Its only button opens that notification (HomeNow's rule). Pure.
     */
    fun understood(kind: Kind, items: List<LumoNotificationItem>, now: ZonedDateTime,
                   readings: Map<String, NotificationReading>? = readings(items, now),
                   projectFlight: (TypedCard.Flight, LumoNotificationItem) -> TypedCard.Flight = { card, _ -> card }): TypedCard? {
        if (readings == null) return null
        return items.firstNotNullOfOrNull { item ->
            val card = readings[item.key]?.card ?: return@firstNotNullOfOrNull null
            val wanted = when (kind) {
                Kind.FLIGHT -> card is TypedCard.Flight
                Kind.PACKAGE -> card is TypedCard.Package
                Kind.BILL -> card is TypedCard.Bill
                Kind.TRIP -> card is TypedCard.Trip
                else -> false
            }
            if (!wanted) return@firstNotNullOfOrNull null
            val filled = fill(card, Evidence(item.title, item.text, item.app, item.key), now)
            when (val safe = onlyItsOwnNotification(filled, item.key)) {
                is TypedCard.Flight -> projectFlight(safe, item)
                else -> safe
            }
        }
    }

    /** Entities from understood text: only fields the reading left empty; the kind and its fields are never changed. */
    fun fill(card: TypedCard, e: Evidence, now: ZonedDateTime): TypedCard = when (card) {
        is TypedCard.Flight -> flight(e, now)?.let { p ->
            card.copy(departs = card.departs ?: p.departs, arrives = card.arrives ?: p.arrives, fromCode = card.fromCode ?: p.fromCode,
                toCode = card.toCode ?: p.toCode, terminal = card.terminal ?: p.terminal, gate = card.gate ?: p.gate,
                flightNo = card.flightNo ?: p.flightNo, source = card.source.ifBlank { p.source })
        } ?: card.copy(source = card.source.ifBlank { sourceLine(e) })
        is TypedCard.Package -> card.copy(
            carrier = card.carrier ?: e.app.takeIf(String::isNotBlank),
            ctas = card.ctas.ifEmpty { listOfNotNull(e.notificationKey?.let { CardCta("Open notification", action = "notification.open", id = it, primary = true) }) },
            source = card.source.ifBlank { sourceLine(e) })
        else -> card
    }

    private fun restaurantEvidence(context: Context, now: ZonedDateTime): List<Evidence> =
        runCatching { ContextStore.upcomingCalendar(context, now.toInstant(), 14) }.getOrDefault(emptyList())
            .filter { row -> ContextBuilder.calendar(row).let { ContextBuilder.meaning(it, MemoryStore.skillState(context).decisions[it.id]) } == "restaurant" }
            .map { Evidence(it.title, it.location, app = "Calendar", atMillis = it.startMillis) }

    private fun trip(context: Context, now: ZonedDateTime): TypedCard.Trip? {
        val trips = ContextStore.upcomingCalendar(context, now.toInstant(), 90).filter { row ->
            ContextBuilder.calendar(row).let { ContextBuilder.meaning(it, MemoryStore.skillState(context).decisions[it.id]) } in setOf("flight", "trip")
        }
            .filter { it.endMillis > now.toInstant().toEpochMilli() && it.endMillis - it.startMillis >= Duration.ofHours(20).toMillis() }
            .distinctBy { it.id }.minByOrNull { it.startMillis } ?: return null
        val inside = runCatching { ContextStore.calendar(context, Instant.ofEpochMilli(trips.startMillis), Instant.ofEpochMilli(trips.endMillis), 20) }
            .getOrDefault(emptyList()).filter { it.id != trips.id }
        return trip(trips.title, trips.startMillis, trips.endMillis, inside.map { Evidence(it.title, it.location, atMillis = it.startMillis) }, now)
    }

    /** Products only from the user's own words ("buy a yoga mat"): shopping notifications aren't read without understanding. */
    private fun products(text: String): TypedCard? = productQuery(text)?.let { query ->
        TypedCard.ProductSheet(TypedCard.Product(query, ctas = storeCtas(query)), "Search for what you asked about; prices open in the store")
    }

    private fun restaurant(context: Context, evidence: Evidence): TypedCard.Restaurant? {
        val pm = context.packageManager
        fun installed(pkg: String) = runCatching { pm.getApplicationInfo(pkg, 0) }.isSuccess
        return restaurant(evidence, zomatoInstalled = installed(ZOMATO), swiggyInstalled = installed(SWIGGY))
    }

    // ---- Pure parsers (unit-tested) -----------------------------------------------------------

    private val codes = Regex("""\b([A-Z]{3})\s*(?:→|->|—|–|-|to)\s*([A-Z]{3})\b""")
    private val flightNo = Regex("""\b(?:flight\s+(?:no\.?\s*)?)?((?:[A-Z]{2}|\d[A-Z]|[A-Z]\d)\s?-?\d{2,4})\b""")
    private val clock = Regex("""\b(\d{1,2}:\d{2}(?:\s?[AaPp]\.?[Mm]\.?)?)""")
    private val gate = Regex("""\bGate\s+([A-Z]?\d{1,3}[A-Z]?)\b""", RegexOption.IGNORE_CASE)
    private val terminal = Regex("""\bTerminal\s+([A-Z0-9]{1,3})\b""", RegexOption.IGNORE_CASE)
    private val timeFormat = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)

    fun flight(e: Evidence, now: ZonedDateTime): TypedCard.Flight? {
        val text = "${e.title}\n${e.body}"
        val code = codes.find(text)
        if (code == null) return null
        val fromCode = code?.groupValues?.get(1)
        val toCode = code?.groupValues?.get(2)
        val number = flightNo.findAll(text).map { it.groupValues[1] }
            .firstOrNull { n -> n.replace(Regex("[\\s-]"), "").let { it != fromCode && it != toCode && it.any(Char::isDigit) && it.length in 4..7 } }
        val times = clock.findAll(text).map { it.groupValues[1].uppercase(Locale.ENGLISH).replace(".", "") }.toList()
        val departs = times.getOrNull(0) ?: e.atMillis?.let { timeFormat.format(Instant.ofEpochMilli(it).atZone(now.zone)) }
        // Leave-by only from a real departure instant (a calendar event): 2 h before, shown as an estimate.
        val leaveBy = e.atMillis?.takeIf { it > now.toInstant().toEpochMilli() }?.let {
            "Leave by ${timeFormat.format(Instant.ofEpochMilli(it).minus(2, ChronoUnit.HOURS).atZone(now.zone))}"
        }
        val airport = fromCode?.let { "$it airport" }
        return TypedCard.Flight(
            fromLine = fromCode!!, toLine = "to ${toCode!!}",
            departs = departs, arrives = times.getOrNull(1), fromCode = fromCode, toCode = toCode,
            terminal = terminal.find(text)?.groupValues?.get(1), gate = gate.find(text)?.groupValues?.get(1),
            flightNo = number, leaveBy = leaveBy,
            ride = airport?.let { a -> Rides.addressService()?.let { Rides.addressLink(it, a) } }?.let { CardCta("Book a ride", it, primary = true) },
            source = sourceLine(e)
        )
    }

    private val flightDate = Regex("""\b(20\d{2}-\d{2}-\d{2})\b""")
    private val statedDeparture = Regex("""\b(?:departs?|departure)\s*(?:at)?\s*[:–-]?\s*(\d{1,2}:\d{2}(?:\s*[ap]m)?)\b""", RegexOption.IGNORE_CASE)
    private val statedArrival = Regex("""\b(?:arrives?|arrival)\s*(?:at)?\s*[:–-]?\s*(\d{1,2}:\d{2}(?:\s*[ap]m)?)\b""", RegexOption.IGNORE_CASE)

    /** Only G's accepted travel classification can admit a notification. These patterns read fields, not intent. */
    internal fun classifiedFlight(item: LumoNotificationItem, now: ZonedDateTime, decision: Decision? = null): TypedCard.Flight? {
        if (ContextBuilder.meaning(ContextBuilder.notification(item), decision) != "flight" || !item.canOpen) return null
        val age = now.toInstant().toEpochMilli() - item.postTime
        if (age !in 0..24 * 3_600_000L) return null
        val flight = flight(Evidence(item.title.take(100), item.text.take(320), item.app, item.key), now) ?: return null
        if (flight.flightNo.isNullOrBlank()) return null
        val text = "${item.title.take(100)}\n${item.text.take(320)}"
        val date = flightDate.find(text)?.groupValues?.get(1)?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
        if (date != null && date.isBefore(now.toLocalDate())) return null
        val depart = statedDeparture.find(text)?.groupValues?.get(1)?.uppercase(Locale.ROOT)
        val arrive = statedArrival.find(text)?.groupValues?.get(1)?.uppercase(Locale.ROOT)
        return flight.copy(departs = depart, arrives = arrive, leaveBy = null, ride = null,
            day = date?.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())),
            open = CardCta("Open flight update",
                action = "notification.open", id = item.key, primary = true))
    }

    private val orderRef = Regex("""\b(?:order|tracking)\s*(?:id\s*[:#]?|#)\s*([A-Z0-9][A-Z0-9-]{3,28})\b""", RegexOption.IGNORE_CASE)
    private val declaredEta = Regex("""\b(?:ETA|estimated delivery)\s*[:–-]\s*(\d{1,2}:\d{2}(?:\s*[ap]m)?|\d{1,3}\s*min(?:utes?)?)\b""", RegexOption.IGNORE_CASE)
    private val itemCount = Regex("""\b(\d{1,3})\s+items?\b""", RegexOption.IGNORE_CASE)

    private val dropOffBy = Regex("""\bdrop[\s-]?off by[:\s]+((?:[A-Z][a-z]{2},?\s+)?[A-Z][a-z]{2,8}\.?\s+\d{1,2})\b""", RegexOption.IGNORE_CASE)
    private val refund = Regex("""\brefund(?:\s+amount)?[:\s]+((?:US\$|[$€£₹])\s?\d[\d,]*(?:\.\d{2})?)""", RegexOption.IGNORE_CASE)
    private val dropOffAt = Regex("""\bdrop[\s-]?off location[:\s]+([^\n]{3,80})""", RegexOption.IGNORE_CASE)

    /** A return's stated labels, read once the item is decided to be an order: "Return: drop off by Mon, Feb 1 at THE UPS STORE". */
    fun orderGist(text: String): String? {
        val by = dropOffBy.find(text)?.groupValues?.get(1) ?: return null
        val at = dropOffAt.find(text)?.groupValues?.get(1)?.substringBefore(',')?.trim()?.trimEnd('.', '…')?.takeIf(String::isNotBlank)
        val back = refund.find(text)?.groupValues?.get(1)
        return "Return: drop off by $by" + at?.let { " at $it" }.orEmpty() + back?.let { " · $it refund" }.orEmpty()
    }

    internal fun classifiedOrder(item: LumoNotificationItem, now: ZonedDateTime, decision: Decision? = null): NotificationReading? {
        val kind = ContextBuilder.meaning(ContextBuilder.notification(item), decision)
        val food = kind == "food"
        if ((kind != "shipment" && !food) || !item.canOpen) return null
        val age = now.toInstant().toEpochMilli() - item.postTime
        if (age !in 0..(if (food) 2 else 24) * 3_600_000L) return null
        val title = item.title.trim().take(70).ifBlank { return null }
        val body = item.text.take(320)
        val order = orderRef.find("$title\n$body")?.groupValues?.get(1)?.takeIf { ref -> ref.any(Char::isDigit) }
        // FOOD also includes restaurant recommendations. A live order needs independent transaction evidence.
        if (food && order == null && !item.ongoing && item.progressMax <= 0) return null
        val estimated = declaredEta.find(body)?.groupValues?.get(1)?.let { "ETA $it" }
        val count = itemCount.find(body)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }?.let { "$it ${if (it == 1) "item" else "items"}" }
        val progress = if (!item.indeterminate && item.progressMax > 0 && item.progress in 0..item.progressMax)
            "${(100L * item.progress / item.progressMax)}%" else null
        val detail = listOfNotNull(estimated, count, progress).joinToString(" · ").ifEmpty { null }
        val card = TypedCard.Package(title, item.app, emptyList(), -1,
            listOf(CardCta("Open order update", action = "notification.open", id = item.key, primary = true)),
            source = "From ${item.app.ifBlank { "your notifications" }}", detail = detail)
        return NotificationReading(NotificationTier.HOME_NOW, decision!!.answers.values.maxOf { it.confidence }.toFloat(), card, title,
            order?.let { "${item.packageName}:${it.uppercase(Locale.ROOT)}" })
    }

    private val billAmount = Regex("""\b(?:total )?amount due\s*[:–-]?\s*((?:₹\s*|INR\s+)[0-9][0-9,]*(?:\.[0-9]{2})?)(?!\d|[.,]\d)""", RegexOption.IGNORE_CASE)
    private val billDate = Regex("""\bdue\s+(?:on\s+|by\s+)?(20\d{2}-\d{2}-\d{2})\b""", RegexOption.IGNORE_CASE)

    /** Reads stated amount and date from an accepted bill; never creates a payment intent or exposes bank fields. */
    internal fun classifiedBill(item: LumoNotificationItem, now: ZonedDateTime, decision: Decision? = null): TypedCard.Bill? {
        if (ContextBuilder.meaning(ContextBuilder.notification(item), decision) != "bill" || !item.canOpen) return null
        if (now.toInstant().toEpochMilli() - item.postTime !in 0..24 * 3_600_000L) return null
        val text = "${item.title.take(100)}\n${item.text.take(320)}"
        val amount = billAmount.find(text)?.takeUnless { match -> text.substring(0, match.range.first).trimEnd().endsWith("minimum", true) }
            ?.groupValues?.get(1) ?: return null
        val date = billDate.find(text)?.groupValues?.get(1)?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() } ?: return null
        if (date.isAfter(now.toLocalDate().plusDays(7))) return null
        return TypedCard.Bill("Bill due", "$amount · ${date.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()))}",
            CardCta("Review bill", action = "notification.open", id = item.key, primary = true), "From ${item.app.ifBlank { "your notifications" }}")
    }

    private val buyQuery = Regex("""\b(?:buy|shop for|price of|find|order)\s+(?:me\s+)?(?:an?\s+|some\s+|the\s+)?(.+?)(?:\s+(?:on|from|at)\s+(?:amazon|flipkart)\b.*)?$""", RegexOption.IGNORE_CASE)

    /** The thing the user wants to buy, in their own words, or null ("my orders" isn't a product). */
    fun productQuery(text: String): String? = buyQuery.find(text.trim().trimEnd('.', '?', '!'))?.groupValues?.get(1)
        ?.let(AskLocal::cleanPlace)?.takeUnless { it.lowercase(Locale.ROOT) in setOf("orders", "order", "my orders", "something") }

    fun storeCtas(query: String, store: String? = null): List<CardCta> {
        val amazon = CardCta("Open in Amazon", "https://www.amazon.in/s?k=" + enc(query), primary = true)
        val flipkart = CardCta("Open in Flipkart", "https://www.flipkart.com/search?q=" + enc(query), primary = store != null && store == "Flipkart")
        return when (store) {
            "Flipkart" -> listOf(flipkart.copy(primary = true))
            "Amazon" -> listOf(amazon)
            else -> listOf(amazon, flipkart.copy(primary = false))
        }
    }

    fun restaurant(e: Evidence, zomatoInstalled: Boolean, swiggyInstalled: Boolean): TypedCard.Restaurant? {
        val name = e.body.lineSequence().firstOrNull()?.trim()?.take(60)?.takeIf(String::isNotBlank) ?: return null
        val address = e.body.lineSequence().firstOrNull()?.trim()?.takeIf { e.app == "Calendar" && it.isNotBlank() }?.take(80)
        val place = listOfNotNull(name, address).joinToString(", ")
        val ctas = buildList {
            MomentActions.normalizedDestination(place)?.let { add(CardCta("Directions", MomentActions.directionsUrl(it), primary = true)) }
            if (zomatoInstalled) add(CardCta("Open in Zomato", action = "app.launch", id = ZOMATO))
            else if (swiggyInstalled) add(CardCta("Open in Swiggy", action = "app.launch", id = SWIGGY))
        }
        return TypedCard.Restaurant(name, address = address, ctas = ctas, source = sourceLine(e))
    }

    fun trip(title: String, startMillis: Long, endMillis: Long, inside: List<Evidence>, now: ZonedDateTime): TypedCard.Trip {
        val zone = now.zone
        // All-day events are stored as UTC-midnight spans; read their dates in UTC so IST doesn't add a day.
        val dayZone = if (startMillis % DAY_MS == 0L && endMillis % DAY_MS == 0L) java.time.ZoneOffset.UTC else zone
        val startDay = Instant.ofEpochMilli(startMillis).atZone(dayZone).toLocalDate()
        val endDay = Instant.ofEpochMilli(endMillis - 1).atZone(dayZone).toLocalDate()
        val days = (ChronoUnit.DAYS.between(startDay, endDay) + 1).coerceAtLeast(1)
        val today = now.toLocalDate()
        val dateLabel = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH)
        val dayLine = when {
            today.isBefore(startDay) -> "${dateLabel.format(startDay)} · in ${ChronoUnit.DAYS.between(today, startDay)} ${if (ChronoUnit.DAYS.between(today, startDay) == 1L) "day" else "days"} · $days ${if (days == 1L) "day" else "days"}"
            else -> "${dateLabel.format(today)} · Day ${ChronoUnit.DAYS.between(startDay, today) + 1} of $days"
        }
        val rowTime = DateTimeFormatter.ofPattern("EEE h:mm a", Locale.ENGLISH)
        val rows = inside.sortedBy { it.atMillis ?: Long.MAX_VALUE }.take(6).map {
            TypedCard.TripRow(it.atMillis?.let { at -> rowTime.format(Instant.ofEpochMilli(at).atZone(zone)) }.orEmpty(), it.title.take(60), it.body.lineSequence().firstOrNull().orEmpty().take(60))
        }
        return TypedCard.Trip(title.take(60), dayLine, rows, "From your calendar")
    }

    fun ride(cue: MomentAction.AppCue, resolved: AskLocal.ResolvedCue?): TypedCard.Ride {
        val service = Rides.forPackage(cue.packageName) ?: Rides.addressService()
        val link = service?.let { Rides.addressLink(it, cue.prefill.destination) }
        return TypedCard.Ride(
            pickup = "Current location", drop = cue.prefill.destination,
            ctas = listOfNotNull(link?.let { CardCta(resolved?.label ?: "Open in ${service.name}", it, primary = true) }),
            source = cue.reason
        )
    }

    /** RFC 3986 query encoding (spaces as %20), JVM-only so the parsers stay unit-testable. */
    fun enc(value: String): String = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun sourceLine(e: Evidence) = when {
        e.app == "Calendar" -> "From your calendar"
        e.app.isNotBlank() -> "From a ${e.app} notification"
        else -> "From your phone"
    }

    private const val DAY_MS = 86_400_000L
    const val ZOMATO = "com.application.zomato"
    const val SWIGGY = "in.swiggy.android"
    val launchable get() = setOf(ZOMATO, SWIGGY) + Rides.services.map { it.pkg }

}
