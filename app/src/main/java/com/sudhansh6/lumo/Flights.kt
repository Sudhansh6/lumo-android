package com.sudhansh6.lumo

import com.sudhansh6.lumo.Airports.Airport

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URLEncoder
import java.time.LocalDate

/** Google Flights is a read-only recipe in the existing background web session, not a prices API or an estimate. */
internal object Flights {
    const val CACHE_MS = 2 * 60 * 60_000L
    private const val SITE = "https://www.google.com"
    private val reader = Mutex()
    private data class Cached(val result: JsonObject, val at: Long)
    private val cache = mutableMapOf<String, Cached>()
    val purpose = RecipePurpose("flights", "One-way Google Flights results", listOf("from", "to", "date", "from_city", "to_city", "from_name", "to_name"),
        """{"from":"IATA","to":"IATA","date":"YYYY-MM-DD","flights":[{"summary":"verbatim visible itinerary","price":"verbatim visible price"}]} — read only the requested airports and date. No estimates, converted amounts, booking, or invented numbers. An unverified route or no visible prices returns an empty flights array.""", "flights.v1")

    fun url(from: String, to: String, date: LocalDate): String =
        "$SITE/travel/flights?hl=en&q=" + URLEncoder.encode("One way flights from $from to $to on $date", "UTF-8")

    /**
     * Fixed recipe view: editing any typed value reruns Query on-phone, never decide or the agent.
     * Each flight is its price line over its verbatim summary as wrapping text: a GenUI Row's title and
     * detail are single-line, which would cut the times and stops at 360 dp.
     */
    fun ui(args: Map<String, String>): String {
        fun quoted(name: String) = JsonPrimitive(args.getValue(name)).toString()
        return """
            ${'$'}from = ${quoted("from")}
            ${'$'}to = ${quoted("to")}
            ${'$'}date = ${quoted("date")}
            data = Query("flights", {from: ${'$'}from, to: ${'$'}to, date: ${'$'}date}, {flights: [], message: "Checking Google Flights…"})
            root = Stack([Title(["Flights"]), Title([Field("airport", ${'$'}from), " → ", Field("airport", ${'$'}to), " · ", Field("date", ${'$'}date)]), Text(data.message), @Each(data.flights, "f", Stack([Title([f.price]), Text(f.summary)])), Button("Open in Google Flights", @OpenUrl("https://www.google.com/travel/flights?hl=en&q=One%20way%20flights%20from%20" + ${'$'}from + "%20to%20" + ${'$'}to + "%20on%20" + ${'$'}date))])
        """.trimIndent()
    }

    /** Only current, route-bound output may contain numbers. Failure always keeps the honest handoff. */
    fun result(output: JsonObject?, from: String, to: String, date: LocalDate, at: Long): JsonObject {
        val bound = output?.get("from") == JsonPrimitive(from) && output["to"] == JsonPrimitive(to) && output["date"] == JsonPrimitive(date.toString())
        val rows = if (bound) (output?.get("flights") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().filter { row ->
            val price = (row["price"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            val summary = (row["summary"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            price.matches(Regex("""(?:US\$|A\$|C\$|[$€£₹¥]|USD |EUR |GBP |INR |QAR |CAD |AUD )\s?\d[\d,]*(?:\.\d{1,2})?""")) && summary.isNotBlank() && summary.length <= 800
        }.take(8) else emptyList()
        return buildJsonObject {
            put("tool", "flights"); put("from", from); put("to", to); put("date", date.toString())
            put("flights", JsonArray(rows)); put("fetchedAt", at); put("expiresAt", at + CACHE_MS)
            put("url", url(from, to, date)); put("actionLabel", "Open in Google Flights")
            put("message", if (rows.isEmpty()) "Prices unavailable. Check Google Flights." else "Prices from Google Flights; confirm before booking.")
        }
    }

    suspend fun read(context: Context, from: Airport, to: Airport, date: LocalDate): JsonObject = reader.withLock {
        val now = System.currentTimeMillis()
        val key = "${from.code}:${to.code}:$date"
        cache.entries.removeAll { now - it.value.at !in 0 until CACHE_MS }
        cache[key]?.let { return@withLock it.result }
        val inputs = mapOf("from" to from.code, "to" to to.code, "date" to date.toString(), "from_city" to from.city, "to_city" to to.city, "from_name" to from.name, "to_name" to to.name)
        val recipe = context.assets.open("recipes/flights.json").bufferedReader().use { Recipes.decode(it.readText()) }
            ?: return@withLock result(null, from.code, to.code, date, now)
        val output = when (val run = RecipeWebClient.run(context, recipe, inputs)) {
            is RecipeRun.Ok -> run.output as? JsonObject
            is RecipeRun.Failed -> { LumoLog.record(LogEvent.ASK_FAILED, state = run.kind); null } // the kind only, never page text
        }
        val at = System.currentTimeMillis()
        val result = result(output, from.code, to.code, date, at)
        // Which check stopped an empty read (1 airports, 2 date, 3 rows) and how many rows it saw; numbers only.
        if ((result["flights"] as JsonArray).isEmpty() && output != null) LumoLog.record(LogEvent.ASK_FAILED, code = (output["gate"] as? JsonPrimitive)?.content?.toIntOrNull(), count = (output["rows"] as? JsonPrimitive)?.content?.toIntOrNull())
        // Do not turn a transient failure into a two-hour failure cache.
        if ((result["flights"] as JsonArray).isNotEmpty()) {
            if (cache.size >= 32) cache.entries.minByOrNull { it.value.at }?.let { cache.remove(it.key) }
            cache[key] = Cached(result, at)
        }
        result
    }
}
