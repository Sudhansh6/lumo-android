package com.sudhansh6.lumo

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

/**
 * Live ride fares through Lumo recipes: the service's own site, in the session the user signed in to once in Lumo,
 * read in the background by its ride.quotes recipe (RecipeRunner; no model call once the recipe works). A missing or
 * broken recipe shows "<Service> prices unavailable: fixing" while Lumo rewrites it. Lumo never fills in a number.
 */
internal object RideQuotes {
    private const val FRESH_MS = RidePrices.FRESH_MS
    private const val WAIT_MS = 30_000L
    private val requests = ConcurrentHashMap<String, Long>()
    private const val RETRY_MS = 60_000L
    private data class Entry(val fare: RideFare, val at: Long, val ttl: Long)
    private val cache = ConcurrentHashMap<String, Entry>()

    // ---- Pure (unit-tested) -------------------------------------------------------------------

    fun tripKey(service: RideService, pickup: LatLng, drop: LatLng): String =
        "${service.id}:${pickup.lat},${pickup.lng}>${drop.lat},${drop.lng}"

    fun inputs(pickup: LatLng, drop: RidePlace): Map<String, String> = mapOf(
        "pickup_lat" to pickup.lat.toString(), "pickup_lng" to pickup.lng.toString(),
        "drop_lat" to drop.at.lat.toString(), "drop_lng" to drop.at.lng.toString(), "drop_name" to drop.name,
    )

    /** A generic prices page or an old selected trip is not evidence about this route. */
    fun usesTrip(recipe: Recipe): Boolean = recipe.steps.any { step ->
        val request = when (step) {
            is RecipeStep.Load -> step.url
            is RecipeStep.Fetch -> step.url + " " + step.body.orEmpty()
            is RecipeStep.Wait -> return@any false
        }
        listOf("pickup_lat", "pickup_lng", "drop_lat", "drop_lng").all { "{{$it}}" in request }
    }

    /** A finished recipe run → the row's fare. */
    fun fareOf(outcome: RecipeOutcome, nowMillis: Long): RideFare = when (outcome) {
        is RecipeOutcome.Ok -> if (!usesTrip(outcome.recipe)) RideFare.Unavailable else
            RecipeSchemas.rideQuotes(outcome.output).getOrNull()?.quotes?.let { RideFare.Live(it, nowMillis) } ?: RideFare.Unavailable
        RecipeOutcome.SignedOut -> RideFare.SignedOut
        is RecipeOutcome.Unavailable -> if (outcome.fixing) RideFare.Fixing else RideFare.Unavailable
    }

    /** While a run is under way: what the row says, from the recipe's state. */
    fun waiting(recipe: Recipe?): RideFare = when (recipe?.status) {
        RecipeStatus.READY -> RideFare.Pending
        RecipeStatus.FAILED -> RideFare.Unavailable
        null, RecipeStatus.STALE, RecipeStatus.FIXING -> RideFare.Fixing
    }

    // ---- Android glue -------------------------------------------------------------------------

    /** The user signed in to the service's site in Lumo and the connector has read it since. */
    fun signedIn(context: Context, service: RideService): Boolean {
        val web = service.web ?: return false
        return runCatching { WebSources.all(context).any { it.url.startsWith("https://") && WebUrls.origin(web) == WebUrls.origin(it.url) && it.state == WebSourceState.SYNCED } }.getOrDefault(false)
    }

    fun fare(context: Context, service: RideService, pickup: LatLng, drop: RidePlace, cachedOnly: Boolean = false, existingRecipeOnly: Boolean = false): RideFare {
        val site = service.web?.let(Recipes::origin) ?: return RideFare.NoWeb
        if (!signedIn(context, service)) return RideFare.SignedOut
        val key = tripKey(service, pickup, drop.at)
        val now = System.currentTimeMillis()
        cache[key]?.takeIf { now - it.at in 0 until it.ttl }?.let { return it.fare }
        requests[key]?.let { started ->
            if (now - started in 0 until WAIT_MS) return RideFare.Pending
            requests.remove(key, started) // A lost callback must not permanently block a later user request.
        }
        if (cachedOnly) return RideFare.Unavailable
        val recipe = runCatching { RecipeRunner.book(context).get(Recipes.id(site, Recipes.RIDE_QUOTES.id)) }.getOrNull()
        if (existingRecipeOnly && (recipe?.status != RecipeStatus.READY || !usesTrip(recipe))) return RideFare.Unavailable
        if (requests.putIfAbsent(key, now) != null) return RideFare.Pending
        val started = RecipeRunner.request(context, site, Recipes.RIDE_QUOTES, inputs(pickup, drop), allowRepair = !existingRecipeOnly) { outcome ->
            val fare = fareOf(outcome, System.currentTimeMillis())
            val at = System.currentTimeMillis()
            cache.entries.removeIf { at - it.value.at !in 0 until it.value.ttl }
            if (cache.size >= 128) cache.entries.minByOrNull { it.value.at }?.let { cache.remove(it.key, it.value) }
            cache[key] = Entry(fare, at, if (fare is RideFare.Live) FRESH_MS else RETRY_MS)
            requests.remove(key, now)
            LumoBus.publish("ride.changed")
        }
        if (!started) {
            requests.remove(key, now) // The site is busy with a different trip; its callback cannot fill this row.
            return RideFare.Unavailable
        }
        return waiting(recipe)
    }
}
