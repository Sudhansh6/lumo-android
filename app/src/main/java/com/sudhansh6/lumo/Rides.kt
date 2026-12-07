package com.sudhansh6.lumo

import android.content.Context
import java.io.File
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A link template from assets/connectors/rides.json: see that file's _doc for the part and placeholder rules. */
@Serializable
data class RideLink(val parts: List<JsonElement> = emptyList(), val requires: Set<String> = emptySet())

@Serializable
data class RideService(
    val id: String, val name: String, @SerialName("package") val pkg: String, val web: String? = null,
    val countries: Set<String> = emptySet(), val book: RideLink? = null, val quote: RideLink? = null,
    /** A fare's product name (lowercase) → a category comparable across services ("standard car"). */
    val products: Map<String, String> = emptyMap(),
) {
    /** Unknown country: don't hide anything. */
    fun serves(country: String?): Boolean = countries.isEmpty() || country.isNullOrBlank() || country.lowercase(Locale.ROOT) in countries
    /** Where this service's own app links start ("olacabs://app/launch?"). */
    val linkPrefix: String? get() = (book?.parts?.firstOrNull() as? JsonPrimitive)?.contentOrNull?.let { it.substringBefore('?') + "?" }
}

@Serializable
private data class RidesFile(val services: List<RideService> = emptyList(), val otherRideApps: Set<String> = emptySet())

/**
 * Ride services are data (assets/connectors/rides.json), not Kotlin branches: adding a service or fixing its link is a
 * file edit. LumoApplication loads the file in every process; JVM unit tests read the bundled copy.
 */
object Rides {
    private const val ASSET = "connectors/rides.json"
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile private var cache: RidesFile? = null

    private fun parse(text: String) = runCatching { json.decodeFromString(RidesFile.serializer(), text) }.getOrNull()?.takeIf { it.services.isNotEmpty() }

    fun load(context: Context) {
        if (cache == null) runCatching { context.assets.open(ASSET).bufferedReader().use { it.readText() } }.getOrNull()?.let(::parse)?.let { cache = it }
    }

    private fun file(): RidesFile = cache ?: listOf("src/main/assets/$ASSET", "app/src/main/assets/$ASSET").map { File(it) }
        .firstOrNull { it.isFile }?.let { parse(it.readText()) }?.also { cache = it } ?: RidesFile()

    val services: List<RideService> get() = file().services
    fun forPackage(pkg: String): RideService? = services.firstOrNull { it.pkg == pkg }
    fun isRideApp(pkg: String): Boolean = forPackage(pkg) != null || pkg in file().otherRideApps

    /** The service's documented prefill link for this trip, or null when it documents none. */
    fun book(service: RideService, name: String?, pickup: LatLng?, drop: LatLng?): String? = fill(service.book, name, pickup, drop)
    /** The service's own page that quotes this trip in the user's signed-in session; null when it has none. */
    fun quote(service: RideService, pickup: LatLng, drop: LatLng): String? = fill(service.quote, null, pickup, drop)
    /** A link that fills only the place's words (no coordinates); null when the service's link can't carry words. */
    fun addressLink(service: RideService, name: String): String? =
        service.book?.takeIf { link -> link.parts.any { "{name}" in it.toString() } }?.let { fill(it, name, null, null) }
    /** The first service, in file order, whose link carries a place's words: the default "Book a ride". */
    fun addressService(): RideService? = services.firstOrNull { addressLink(it, "x") != null }

    private val slot = Regex("""\{(pickup\.lat|pickup\.lng|drop\.lat|drop\.lng|name)\}""")

    internal fun fill(link: RideLink?, name: String?, pickup: LatLng?, drop: LatLng?): String? {
        link ?: return null
        if ("pickup" in link.requires && pickup == null || "drop" in link.requires && drop == null) return null
        val values = buildMap {
            pickup?.let { put("pickup.lat", it.lat.toString()); put("pickup.lng", it.lng.toString()) }
            drop?.let { put("drop.lat", it.lat.toString()); put("drop.lng", it.lng.toString()) }
            name?.trim()?.takeIf(String::isNotBlank)?.let { put("name", TypedCardRules.enc(it.take(200))) }
        }
        fun part(text: String): String? {
            var complete = true
            val out = slot.replace(text) { values[it.groupValues[1]] ?: run { complete = false; "" } }
            return out.takeIf { complete }
        }
        return link.parts.joinToString("") { element ->
            when (element) {
                is JsonArray -> element.firstNotNullOfOrNull { (it as? JsonPrimitive)?.contentOrNull?.let(::part) }.orEmpty()
                is JsonPrimitive -> element.contentOrNull?.let(::part).orEmpty()
                else -> ""
            }
        }.ifBlank { null }
    }
}
