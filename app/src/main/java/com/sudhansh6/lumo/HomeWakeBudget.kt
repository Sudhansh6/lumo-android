package com.sudhansh6.lumo

/** Resource floor, not a ranking policy. Frequent clock pulses don't each create a durable job.
 * Other signals still persist in the inbox. START's first pass is immediate, later automatic passes
 * batch together; elapsedRealtime is supplied by Android so clock edits don't extend the budget.
 */
internal class HomeWakeBudget {
    private var tick: Long? = null
    private var lastStart: Long? = null

    @Synchronized
    fun shouldSignal(topic: String, elapsed: Long): Boolean {
        if (topic != "time.tick") return true
        val last = tick
        if (last != null && elapsed - last < 5 * 60_000L) return false
        tick = elapsed
        return true
    }

    fun waitFor(reasons: Set<LauncherWake>, elapsed: Long, quietBackoff: Boolean = false): Long {
        val last = lastStart ?: return 0
        val immediate = reasons.any { it == LauncherWake.CONFIG || it == LauncherWake.ARRIVAL }
        val cadence = when {
            immediate -> 1_000L
            quietBackoff && reasons == setOf(LauncherWake.SOURCE) -> 60_000L
            else -> 30_000L
        }
        return (cadence - (elapsed - last)).coerceIn(0, cadence)
    }

    fun started(elapsed: Long) { lastStart = elapsed }
}
