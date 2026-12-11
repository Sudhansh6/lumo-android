package com.sudhansh6.lumo

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import android.telephony.TelephonyManager
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class LatLng(val lat: Double, val lng: Double)

/** A real place the platform geocoder found for the user's words, nearest to them. Lumo bundles no place lists. */
data class RidePlace(val name: String, val at: LatLng)

/**
 * One ride service: its app, the web site that quotes a trip once the user signed in to it in Lumo (when it has one), and the
 * countries it runs in (ISO 3166 alpha-2, lowercase; empty = worldwide).
 */
/** One fare the service's own page showed for this trip ("Go", "₹312"), with its pickup time when shown. */
data class RideQuote(val product: String, val price: String, val amount: Double, val etaMin: Int? = null, val currency: String? = null)

/** What Lumo knows about a service's fare for this trip. Only [Live] carries a number, and only the service's own. */
sealed interface RideFare {
    /** The service has no web page that quotes a trip: its app shows the fare. */
    data object NoWeb : RideFare
    data object SignedOut : RideFare
    data object Pending : RideFare
    /** Its recipe broke and Lumo is rewriting it in the background (Sources shows the error). */
    data object Fixing : RideFare
    /** Signed in, but its page showed no fare for this trip. */
    data object Unavailable : RideFare
    data class Live(val quotes: List<RideQuote>, val atMillis: Long) : RideFare
}

/**
 * Flow 1 (docs/SPEC.md): rides to a place, one row per installed ride app.
 * - Pickup is the phone's current location; the destination is the nearest real place Android's geocoder finds for the
 *   user's words (a flight's departure airport comes from the booking's own airport code). The card shows the place and
 *   its distance, and the user can change it inline.
 * - Fares are live quotes that a ride service's own web page showed in the user's signed-in session (the generic web
 *   connector; the user signs in once in Lumo). Otherwise the row says "Sign in to see fares". Lumo never makes up a fare.
 * - "Open app" hands off this trip to the Android app. Lumo never books.
 */
object RideCompare {
    /** The ride services: a `ride.json` in each service's skill folder. */
    val services: List<RideService> get() = Rides.services

    /** What a card needs: the pickup fix, how to place words, each service's sign-in and its fare for a trip. Injected so it is testable. */
    data class Inputs(
        val pickup: LatLng?,
        val resolve: (String) -> RidePlace?,
        val signedIn: (RideService) -> Boolean,
        val fare: (RideService, LatLng, RidePlace) -> RideFare,
        val nowMillis: Long = System.currentTimeMillis(),
        /** Where the phone is (its mobile network's country): only services that run here get a row. */
        val country: String? = null,
    )

    // ---- Pure (unit-tested) -------------------------------------------------------------------

    fun haversineKm(a: LatLng, b: LatLng): Double {
        val r = 6371.0
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLng = Math.toRadians(b.lng - a.lng)
        val h = sin(dLat / 2).let { it * it } + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLng / 2).let { it * it }
        return 2 * r * asin(sqrt(h))
    }

    private fun point(lat: Double?, lng: Double?): LatLng? = if (lat != null && lng != null && lat in -90.0..90.0 && lng in -180.0..180.0) LatLng(lat, lng) else null
    private val geo = Regex("""(?<![\d.])(-?\d{1,2}\.\d{3,})\s*,\s*(-?\d{1,3}\.\d{3,})(?![\d.])""")

    /** Explicit coordinates in the user's words ("12.97, 77.59"), else null. */
    fun coordinates(text: String): LatLng? = geo.find(text)?.let { m -> point(m.groupValues[1].toDoubleOrNull(), m.groupValues[2].toDoubleOrNull()) }

    /** The geocoder's candidates → the one nearest the pickup, within [maxKm]; without a pickup, the geocoder's first. */
    fun nearest(candidates: List<RidePlace>, pickup: LatLng?, maxKm: Double = 150.0): RidePlace? =
        if (pickup == null) candidates.firstOrNull()
        else candidates.map { it to haversineKm(pickup, it.at) }.filter { it.second <= maxKm }.minByOrNull { it.second }?.first

    /** A short name for a geocoder result: its feature name (not a bare house number) and locality, else its first address line. */
    fun placeName(feature: String?, locality: String?, line: String?, fallback: String): String {
        val parts = listOfNotNull(feature?.trim()?.takeIf { it.isNotEmpty() && !it.all { c -> c.isDigit() || c == '-' } }, locality?.trim()?.takeIf(String::isNotEmpty))
            .distinctBy { it.lowercase(Locale.ROOT) }
        return (parts.joinToString(", ").ifEmpty { line?.trim().orEmpty() }.ifEmpty { fallback }).take(60)
    }

    private fun km(value: Double) = if (value < 10) String.format(Locale.ROOT, "%.1f", value) else value.roundToInt().toString()
    private fun ago(atMillis: Long, nowMillis: Long): String = ((nowMillis - atMillis) / 60_000L).let { if (it < 1) "just now" else "$it min ago" }
    private val clock = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)

    const val ABOUT = "Fares are live quotes from each service's own site, where you signed in once in Lumo; a Lumo skill reads them in " +
        "the background (Settings → Lumo's mind → Skills). Without that, Lumo shows no " +
        "fare. Website sign-in is separate from the Android app. Places come from Android's geocoder; distance is straight-line. " +
        "Open app passes the trip when supported. Review and confirm with the provider; Lumo never books."

    /** ONE ride card for [query] (the user's words, a calendar location, "BLR airport"). Null when no ride app is installed. */
    fun compare(
        inputs: Inputs, installed: (String) -> Boolean, query: String, now: ZonedDateTime,
        event: CalendarContext? = null, source: String = ""
    ): TypedCard.RideCompare? {
        val apps = services.filter { installed(it.pkg) && it.serves(inputs.country) }.ifEmpty { return null }
        val asked = query.replace(Regex("\\s+"), " ").trim().trimEnd('.', '?', '!').take(80).ifEmpty { return null }
        val place = inputs.resolve(asked)
        val pickup = inputs.pickup
        val distance = if (place != null && pickup != null) haversineKm(pickup, place.at) else null
        data class Row(val service: RideService, val fare: RideFare)
        val rows = apps.map { s ->
            val fare = when {
                s.web == null -> RideFare.NoWeb
                !inputs.signedIn(s) -> RideFare.SignedOut
                place == null || pickup == null -> RideFare.Unavailable
                else -> inputs.fare(s, pickup, place)
            }
            Row(s, if (fare is RideFare.Live && !RidePrices.fresh(fare, inputs.nowMillis)) RideFare.Unavailable else fare)
        }
        val comparison = RidePrices.compare(rows.mapNotNull { r -> (r.fare as? RideFare.Live)?.let { r.service.id to it } }.toMap(), inputs.nowMillis)
        val ordered = rows.sortedBy { comparison?.offers?.get(it.service.id)?.amount ?: Double.MAX_VALUE }
        val best = comparison?.offers?.values?.minOfOrNull { it.amount }
        val name = place?.name ?: asked
        val rideRows = ordered.map { row ->
            val s = row.service
            val matched = comparison?.offers?.get(s.id)
            val quote = matched ?: (row.fare as? RideFare.Live)?.quotes?.firstOrNull()
            val detail = when (val fare = row.fare) {
                is RideFare.Live -> listOfNotNull(quote!!.product, quote.etaMin?.let { "Pickup in $it min" }).joinToString(" · ") +
                    " · live from ${s.name}, ${ago(fare.atMillis, inputs.nowMillis)}"
                RideFare.Fixing -> "${s.name} prices unavailable: fixing"
                RideFare.SignedOut -> "Sign in to the provider’s website to show fares here"
                RideFare.Pending -> "Getting the live fare…"
                RideFare.Unavailable -> if (place == null || pickup == null) "${s.name} shows its fare" else "${s.name} prices unavailable. Its app shows them."
                RideFare.NoWeb -> "${s.name} shows its fare in its app"
            }
            val also = (row.fare as? RideFare.Live)?.quotes?.filter { it != quote }?.take(2)?.joinToString(" · ") { "${it.product} ${it.price}" }?.ifEmpty { null }
            TypedCard.RideRow(
                app = s.name, fare = quote?.price, detail = detail, also = also,
                cheapest = best != null && matched?.amount == best,
                book = CardCta("Open app", action = "ride.book", id = bookId(s, name, place?.at, pickup)),
                signIn = CardCta("Sign in to site", action = "ride.signin", id = s.id).takeIf { row.fare == RideFare.SignedOut }
            )
        }
        val header = "To $name" + distance?.let { " · ${km(it)} km straight-line" }.orEmpty()
        val note = when {
            place == null && pickup == null -> "Couldn't find “${asked.take(40)}”. Turn on location for live fares, or change it below."
            place == null -> "Couldn't find “${asked.take(40)}” near you. Change it below."
            pickup == null -> "Turn on location to see the distance and live fares."
            else -> null
        }
        val primary = rideRows.firstOrNull { it.cheapest }?.let(::primaryCta)
        val footer = event?.let { "For ${clock.format(Instant.ofEpochMilli(it.startMillis).atZone(now.zone))} · ${it.title.take(40)}" }
        return TypedCard.RideCompare(header, name, asked, rideRows, primary, note, footer, ABOUT, source, resolved = distance != null,
            comparison = comparison?.category, awaitingQuotes = rows.any { it.fare == RideFare.Pending || it.fare == RideFare.Fixing },
            expiresAt = rows.mapNotNull { (it.fare as? RideFare.Live)?.atMillis }.minOrNull()?.plus(RidePrices.FRESH_MS))
    }

    /** Opaque, validated booking token for the bridge: service id, destination name and coordinates. */
    fun bookId(service: RideService, name: String, at: LatLng?, pickup: LatLng? = null): String = listOf(
        "app" to service.id, "name" to name, "lat" to (at?.lat?.toString() ?: ""), "lng" to (at?.lng?.toString() ?: ""),
        "fromLat" to pickup?.lat?.toString().orEmpty(), "fromLng" to pickup?.lng?.toString().orEmpty()
    ).joinToString("&") { (k, v) -> k + "=" + TypedCardRules.enc(v) }

    internal const val MAX_HANDOFF_ID = 2048

    fun parseBookId(id: String): Map<String, String> = runCatching {
        require(id.length in 1..MAX_HANDOFF_ID)
        id.split('&').mapNotNull { part ->
            val i = part.indexOf('=').takeIf { it > 0 } ?: return@mapNotNull null
            part.substring(0, i) to java.net.URLDecoder.decode(part.substring(i + 1), "UTF-8")
        }.toMap()
    }.getOrDefault(emptyMap())

    /** The tap target for a row: the service's documented link at this trip, or none (MomentActions launches it and copies the destination). */
    fun cue(bookId: String, pickup: LatLng?): MomentAction.AppCue? {
        val params = parseBookId(bookId)
        val service = services.firstOrNull { it.id == params["app"] } ?: return null
        val name = params["name"]?.trim()?.takeIf(String::isNotBlank) ?: return null
        val drop = point(params["lat"]?.toDoubleOrNull(), params["lng"]?.toDoubleOrNull())
        val origin = point(params["fromLat"]?.toDoubleOrNull(), params["fromLng"]?.toDoubleOrNull()) ?: pickup
        return MomentAction.AppCue("Open ${service.name} app", service.pkg, bookingLink(service, name, origin, drop), MomentPrefill(name), "Ride to ${name.take(40)}")
    }

    private fun primaryCta(row: TypedCard.RideRow): CardCta {
        val label = if (row.book.action == "ride.site") "Open ${row.app} fare site" else "Open ${row.app} app"
        return row.book.copy(label = label + (row.fare?.let { " · $it" }.orEmpty()), primary = true)
    }

    internal data class WebsiteTarget(val service: RideService, val url: String)

    /** Reconstruct the provider's website for the same quoted trip. Do not send it to Android app-link routing. */
    internal fun websiteTarget(id: String): WebsiteTarget? {
        val args = parseBookId(id)
        val service = services.firstOrNull { it.id == args["app"] } ?: return null
        val origin = service.web?.let(WebUrls::normalize)?.let(WebUrls::origin) ?: return null
        val pickup = point(args["fromLat"]?.toDoubleOrNull(), args["fromLng"]?.toDoubleOrNull()) ?: return null
        val drop = point(args["lat"]?.toDoubleOrNull(), args["lng"]?.toDoubleOrNull()) ?: return null
        val url = quoteUrl(service, pickup, drop)?.let(WebUrls::normalize)?.takeIf { WebUrls.origin(it) == origin } ?: return null
        return WebsiteTarget(service, url)
    }

    internal fun websiteRow(row: TypedCard.RideRow): TypedCard.RideRow? =
        websiteTarget(row.book.id)?.let {
            row.copy(book = CardCta("Open fare site", action = "ride.site", id = row.book.id), signIn = null,
                detail = if (row.fare == null) "Check the fare on the provider’s site." else row.detail)
        }

    fun bookingLink(service: RideService, name: String, pickup: LatLng?, drop: LatLng?): String? = Rides.book(service, name, pickup, drop)
    fun quoteUrl(service: RideService, pickup: LatLng, drop: LatLng): String? = Rides.quote(service, pickup, drop)

    internal fun usableFix(ageNanos: Long, accuracyMeters: Float): Boolean =
        ageNanos in 0..900_000_000_000L && accuracyMeters in 0f..1_500f

    // ---- Android glue -------------------------------------------------------------------------

    private const val DEBUG_PREFS = "lumo.debug.ride"
    @Volatile private var freshFix: Location? = null
    @Volatile private var askedFixAt = 0L

    fun inputs(context: Context, cachedOnly: Boolean = false): Inputs {
        val app = context.applicationContext
        val pickup = pickup(app, cachedOnly)
        return Inputs(pickup, resolve = { RidePlaces.resolve(app, it, pickup, cachedOnly) }, signedIn = { RideQuotes.signedIn(app, it) },
            fare = { s, a, b -> RideQuotes.fare(app, s, a, b, cachedOnly) }, country = country(app))
    }

    /**
     * Pickup = the phone's current location (the platform fused provider where there is one), read on the device only.
     * Without a recent fix it asks for one once a minute; the fix republishes "ride.changed" so the card fills in.
     * Debug builds can pin an invented test pickup.
     */
    fun pickup(context: Context, cachedOnly: Boolean = false): LatLng? {
        if (BuildConfig.DEBUG) {
            val prefs = context.getSharedPreferences(DEBUG_PREFS, Context.MODE_PRIVATE)
            if (prefs.contains("lat")) return LatLng(prefs.getFloat("lat", 0f).toDouble(), prefs.getFloat("lng", 0f).toDouble())
        }
        if (TestData.shown(context)) return null
        val granted = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            .any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        if (!granted) return null
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        return runCatching {
            val now = SystemClock.elapsedRealtimeNanos()
            @Suppress("MissingPermission")
            val fixes = manager.getProviders(true).mapNotNull { manager.getLastKnownLocation(it) } + listOfNotNull(freshFix)
            val best = fixes.filter { it.hasAccuracy() && usableFix(now - it.elapsedRealtimeNanos, it.accuracy) }.maxByOrNull { it.elapsedRealtimeNanos }
            if (best == null && !cachedOnly) requestFix(context, manager)
            best?.let { point(it.latitude, it.longitude) }
        }.getOrNull()
    }

    private fun requestFix(context: Context, manager: LocationManager) {
        val now = SystemClock.elapsedRealtime()
        if (now - askedFixAt < 60_000L) return
        askedFixAt = now
        val provider = listOf(LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .firstOrNull { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) } ?: return
        val got = { fix: Location? -> if (fix != null) { freshFix = fix; LumoBus.publish("ride.changed") } }
        runCatching {
            @Suppress("MissingPermission")
            if (Build.VERSION.SDK_INT >= 30) manager.getCurrentLocation(provider, null, context.mainExecutor) { got(it) }
            // Android 10 has no getCurrentLocation: one update from the same provider, then the listener is dropped.
            else @Suppress("DEPRECATION") manager.requestSingleUpdate(provider, object : android.location.LocationListener {
                override fun onLocationChanged(fix: Location) { got(fix) }
                @Deprecated("Android 10 still calls it") override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit
                override fun onProviderEnabled(provider: String) = Unit
                override fun onProviderDisabled(provider: String) = Unit
            }, android.os.Looper.getMainLooper())
        }
    }

    /** Debug only: pin or clear an invented pickup so phone tests never read the user's real location. */
    fun setDebugPickup(context: Context, at: LatLng?) {
        if (!BuildConfig.DEBUG) return
        context.getSharedPreferences(DEBUG_PREFS, Context.MODE_PRIVATE).edit().apply {
            if (at == null) clear() else putFloat("lat", at.lat.toFloat()).putFloat("lng", at.lng.toFloat())
        }.apply()
    }

    /** Installed and enabled: a disabled app (e.g. one kept for another country) gets no row. */
    private fun installed(context: Context): (String) -> Boolean = { pkg -> runCatching { context.packageManager.getApplicationInfo(pkg, 0).enabled }.getOrDefault(false) }

    /** The mobile network's country (no permission needed), else the SIM's; null when neither is known. */
    private fun country(context: Context): String? = runCatching {
        val phone = context.getSystemService(TelephonyManager::class.java)
        phone.networkCountryIso.ifBlank { phone.simCountryIso }.lowercase(Locale.ROOT).ifBlank { null }
    }.getOrNull()

    /** Trigger (d): Ask "how do I get to …", "cab to …" (IO thread: the geocoder may use the network). */
    fun forAsk(context: Context, place: String, now: ZonedDateTime = ZonedDateTime.now()): TypedCard.RideCompare? = runCatching {
        compare(inputs(context), installed(context), place, now)
    }.getOrNull()

    /** A direct local Ask: resolve both ends once; quote refreshes never move either pin. */
    internal fun forAsk(context: Context, trip: AskTrip): AskTravel.Plan = AskTravel.plan(trip,
        fix = { pickup(context, cachedOnly = true) }, resolve = { name, _ -> RidePlaces.matchForAsk(context, name) })

    internal fun askCard(context: Context, route: AskTravel.Plan.Route, cachedOnly: Boolean, finished: Boolean): TypedCard.RideCompare {
        if (!route.trip.compareFares) return TypedCard.RideCompare("To ${route.trip.destination}", route.trip.destination,
            route.trip.destination, emptyList(), null, null, null, "Check the driving route and traffic in Maps.",
            source = "Pickup: ${route.pickupLabel}", route = CardCta("Check driving time in Google Maps", uri = route.url))
        val now = ZonedDateTime.now()
        val inputs = Inputs(route.pickup, { route.drop }, { RideQuotes.signedIn(context, it) }, { service, from, to ->
            when (val fare = RideQuotes.fare(context, service, from, to, cachedOnly, existingRecipeOnly = true)) {
                RideFare.Pending, RideFare.Fixing -> if (finished) RideFare.Unavailable else fare
                else -> fare
            }
        }, country = country(context))
        // If either named pin couldn't be verified, Maps can still resolve the user's words on tap. Don't offer a ride for another pickup.
        val installed = installed(context)
        val webOnly = services.filter { !installed(it.pkg) && it.web != null && it.serves(inputs.country) && inputs.signedIn(it) }
        val card = if (route.pickup == null || route.drop == null) null else compare(inputs, { pkg -> installed(pkg) || webOnly.any { it.pkg == pkg } }, route.trip.destination, now)
        val base = card ?: TypedCard.RideCompare("To ${route.drop?.name ?: route.trip.destination}", route.trip.destination, route.trip.destination,
            emptyList(), null, null, null, ABOUT)
        val status = when {
            base.comparison != null -> "Lowest shown for ${base.comparison} across matching services."
            base.awaitingQuotes -> "Checking connected ride services. Only matching fares can be compared."
            base.rows.any { it.fare != null } -> "Not enough matching live fares to pick a cheapest ride."
            route.pickup == null || route.drop == null -> "I couldn't verify both places for live fares. Check the route in Maps."
            base.rows.isEmpty() -> "No supported ride app or connected fare site is available."
            else -> "No comparable live fares available."
        }
        val rows = base.rows.mapNotNull { row ->
            if (webOnly.any { it.name == row.app }) websiteRow(row) else row
        }
        return base.copy(rows = rows, primary = rows.firstOrNull { it.cheapest }?.let(::primaryCta),
            source = "Pickup: ${route.pickupLabel}", note = status, route = CardCta("Check driving time in Google Maps", uri = route.url),
            about = "Named places come from Android's geocoder. Distances are straight-line, not road distances. Driving time comes from Maps when you open the route. Fares come from signed-in ride sites and expire after five minutes. Site sign-in is for fare checks only. Review and confirm the ride with the provider; Lumo never books.")
    }

    /** Bridge "ride.book": the user's tap opens the service at this trip; one launch path with Home's cues (MomentActions.open). */
    fun book(context: Context, id: String): Boolean {
        val cue = cue(id, null) ?: return false
        return MomentActions.open(context, cue)
    }

    /** Sign in to the separate fare website manually in Lumo. */
    fun signIn(context: Context, serviceId: String) {
        if (context.phoneLocked()) return
        val web = services.firstOrNull { it.id == serviceId }?.web ?: return
        val source = WebSources.add(context, web) ?: return
        openSite(context, source, source.url, signIn = true)
    }

    /** Existing connector only: a fare handoff does not create a source or schedule a sync. */
    fun openWebsite(context: Context, id: String) {
        if (context.phoneLocked()) return
        val target = websiteTarget(id) ?: return
        val origin = WebUrls.origin(target.url) ?: return
        val source = WebSources.all(context).firstOrNull {
            it.state == WebSourceState.SYNCED && it.url.startsWith("https://") && WebUrls.origin(it.url) == origin
        } ?: return
        openSite(context, source, target.url, signIn = false)
    }

    private fun openSite(context: Context, source: WebSource, url: String, signIn: Boolean) {
        if (context.phoneLocked()) return
        runCatching {
            context.startActivity(Intent(context, ConnectorLoginActivity::class.java)
                .putExtra(ConnectorLoginActivity.EXTRA_ID, source.id)
                .putExtra(ConnectorLoginActivity.EXTRA_URL, url)
                .putExtra(ConnectorLoginActivity.EXTRA_SHOW_HINT, signIn)
                .putExtra(ConnectorLoginActivity.EXTRA_SYNC_ON_CLOSE, signIn)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { LumoLog.record(LogEvent.GENUI_OPEN_FAILED, failure = it) }
    }

    /** Bridge "ride.retarget": the user changed the card's place; [query] keeps its new words until they change it again. */
    fun retarget(context: Context, query: String, text: String) {
        RidePlaces.override(context, query, text)
        LumoBus.publish("ride.changed")
    }
}

/**
 * Words → a real place: the user's own correction for those words if any, explicit coordinates, else Android's
 * geocoder (biased to a box around the pickup, nearest result). The geocoder is the platform's; the words and the
 * box are all it receives. Results are cached in memory for 30 minutes.
 */
internal object RidePlaces {
    private const val PREFS = "ride_places"
    private const val TTL_MS = 30 * 60_000L
    private val cache = ConcurrentHashMap<String, Pair<Long, RidePlace?>>()

    private fun key(text: String) = text.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim().take(80)

    fun override(context: Context, query: String, text: String) {
        val to = text.replace(Regex("\\s+"), " ").trim().take(80)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            if (to.isEmpty() || key(to) == key(query)) remove(key(query)) else putString(key(query), to)
        }.apply()
    }

    fun overridden(context: Context, query: String): String? = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key(query), null)

    fun resolve(context: Context, query: String, pickup: LatLng?, cachedOnly: Boolean = false): RidePlace? {
        val asked = overridden(context, query) ?: query
        RideCompare.coordinates(asked)?.let { return RidePlace(asked.take(60), it) }
        if (!Geocoder.isPresent()) return null
        val cacheKey = key(asked) + "@" + (pickup?.let { String.format(Locale.ROOT, "%.2f,%.2f", it.lat, it.lng) } ?: "-")
        cache[cacheKey]?.takeIf { System.currentTimeMillis() - it.first < TTL_MS }?.let { return it.second }
        if (cachedOnly) return null
        val found = runCatching { geocode(context, asked, pickup) }.getOrElse { return null } // offline: try again next time
        cache[cacheKey] = System.currentTimeMillis() to found
        return found
    }

    /** Use the existing Android geocoder, not a new routing endpoint. Multiple distinct matches require a question. */
    @Suppress("DEPRECATION")
    fun matchForAsk(context: Context, words: String): AskTravel.Match {
        RideCompare.coordinates(words)?.takeIf { words.matches(Regex("-?\\d+(?:\\.\\d+)?\\s*,\\s*-?\\d+(?:\\.\\d+)?")) }?.let { return AskTravel.Match.One(RidePlace(words, it)) }
        val candidates = runCatching {
            if (!Geocoder.isPresent()) return AskTravel.Match.Missing
            val geocoder = Geocoder(context, Locale.getDefault())
            // No pickup bias: the requested destination can be intercity. Don't send the phone fix to the geocoder
            // or silently substitute a similarly named place near the starting point.
            geocoder.getFromLocationName(words, 5).orEmpty().filter { it.hasLatitude() && it.hasLongitude() }.map {
                RidePlace(RideCompare.placeName(it.featureName, it.locality, it.getAddressLine(0), words), LatLng(it.latitude, it.longitude))
            }
        }.getOrDefault(emptyList())
        val first = candidates.firstOrNull() ?: return AskTravel.Match.Missing
        return if (candidates.any { RideCompare.haversineKm(first.at, it.at) > 0.25 }) AskTravel.Match.Many else AskTravel.Match.One(first)
    }

    @Suppress("DEPRECATION") // the blocking call; callers are on an IO thread
    private fun geocode(context: Context, asked: String, pickup: LatLng?): RidePlace? {
        val geocoder = Geocoder(context, Locale.getDefault())
        fun places(list: List<Address>?) = list.orEmpty().filter { it.hasLatitude() && it.hasLongitude() }.map {
            RidePlace(RideCompare.placeName(it.featureName, it.locality, it.getAddressLine(0), asked), LatLng(it.latitude, it.longitude))
        }
        if (pickup == null) return RideCompare.nearest(places(geocoder.getFromLocationName(asked, 3)), null)
        val dLat = 0.45
        val dLng = (0.45 / cos(Math.toRadians(pickup.lat)).coerceAtLeast(0.1)).coerceAtMost(10.0)
        val near = places(geocoder.getFromLocationName(asked, 8, (pickup.lat - dLat).coerceAtLeast(-90.0), (pickup.lng - dLng).coerceAtLeast(-180.0),
            (pickup.lat + dLat).coerceAtMost(90.0), (pickup.lng + dLng).coerceAtMost(180.0)))
        return RideCompare.nearest(near.ifEmpty { places(geocoder.getFromLocationName(asked, 8)) }, pickup)
    }
}
