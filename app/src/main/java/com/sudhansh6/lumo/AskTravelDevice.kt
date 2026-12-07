package com.sudhansh6.lumo

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** plan_trip's only device boundary; injectable for end-to-end local turns without a phone or real locations. */
internal interface AskTravelClient {
    fun available(): Boolean
    suspend fun plan(trip: AskTrip): AskTravel.Plan
    suspend fun snapshot(route: AskTravel.Plan.Route, cacheOnly: Boolean, finished: Boolean): TypedCard.RideCompare
    fun elapsed(): Long
    fun now(): Long
}

internal class PhoneTravel(private val context: Context) : AskTravelClient {
    override fun available() = FocusRuntime.unlocked(context)
    override suspend fun plan(trip: AskTrip) = withTimeoutOrNull(6_000L) {
        runInterruptible(Dispatchers.IO) { RideCompare.forAsk(context, trip) }
    } ?: withContext(Dispatchers.IO) {
        // A slow/offline geocoder isn't a reason to wait indefinitely for the user's route link.
        AskTravel.plan(trip, { RideCompare.pickup(context, cachedOnly = true) }, { _, _ -> AskTravel.Match.Missing })
    }
    override suspend fun snapshot(route: AskTravel.Plan.Route, cacheOnly: Boolean, finished: Boolean) = withContext(Dispatchers.IO) {
        RideCompare.askCard(context, route, cacheOnly, finished)
    }
    override fun elapsed() = SystemClock.elapsedRealtime()
    override fun now() = System.currentTimeMillis()
}
