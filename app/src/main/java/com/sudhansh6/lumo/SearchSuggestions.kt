package com.sudhansh6.lumo

import android.content.Context

/** One app's history in Lumo's own launch log. */
data class LaunchStat(val count: Int, val lastMillis: Long)

/**
 * Search's zero-state data: Lumo's own app-launch log and the user's recent searches. Both live only
 * in app-private preferences and are never sent anywhere.
 */
object SearchSuggestions {
    private const val PREFS = "search_local"
    private const val LAUNCHES = "launches"
    private const val RECENTS = "recents"
    /** Few enough to stay one calm row or two (the user found eight crowded). */
    const val MAX_RECENTS = 5
    private const val HALF_LIFE_MS = 7L * 24 * 60 * 60 * 1000

    /** Frequency x recency: every launch counts, halved for each week since the latest one. */
    fun score(stat: LaunchStat, now: Long): Double =
        stat.count * Math.pow(0.5, (now - stat.lastMillis).coerceAtLeast(0L) / HALF_LIFE_MS.toDouble())

    /** Components, best first; ties break by component name so the order is stable. */
    fun rank(stats: Map<String, LaunchStat>, now: Long): List<String> =
        stats.entries.sortedWith(compareByDescending<Map.Entry<String, LaunchStat>> { score(it.value, now) }.thenBy { it.key })
            .map { it.key }

    fun withLaunch(stats: Map<String, LaunchStat>, component: String, now: Long): Map<String, LaunchStat> =
        stats + (component to LaunchStat((stats[component]?.count ?: 0) + 1, now))

    /** Newest first, case-insensitively distinct, at most [MAX_RECENTS]. Blank queries are not kept. */
    fun withRecent(recents: List<String>, query: String): List<String> {
        val normalized = query.trim().replace(Regex("\\s+"), " ")
        if (normalized.isEmpty()) return recents
        return (listOf(normalized) + recents.filterNot { it.equals(normalized, ignoreCase = true) }).take(MAX_RECENTS)
    }

    fun encodeLaunches(stats: Map<String, LaunchStat>): String =
        stats.entries.joinToString("\n") { (component, stat) -> "$component\t${stat.count}\t${stat.lastMillis}" }

    fun decodeLaunches(encoded: String): Map<String, LaunchStat> = encoded.lineSequence().mapNotNull { line ->
        val fields = line.split('\t')
        val count = fields.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null
        val last = fields.getOrNull(2)?.toLongOrNull() ?: return@mapNotNull null
        fields[0].takeIf(String::isNotBlank)?.let { it to LaunchStat(count, last) }
    }.toMap()

    @Volatile private var cached: Map<String, LaunchStat>? = null

    fun launches(context: Context): Map<String, LaunchStat> =
        decodeLaunches(prefs(context).getString(LAUNCHES, null).orEmpty()).also { cached = it }

    /** The launch log from memory after the first read: Search ranks apps with it on every keystroke. */
    fun launchesCached(context: Context): Map<String, LaunchStat> = cached ?: launches(context)

    fun recordLaunch(context: Context, component: String) = synchronized(this) {
        val updated = withLaunch(launches(context), component, System.currentTimeMillis())
        cached = updated
        prefs(context).edit().putString(LAUNCHES, encodeLaunches(updated)).apply()
    }

    fun recents(context: Context): List<String> =
        prefs(context).getString(RECENTS, null).orEmpty().split('\n').filter(String::isNotBlank).take(MAX_RECENTS)

    fun recordSearch(context: Context, query: String) = synchronized(this) {
        prefs(context).edit().putString(RECENTS, withRecent(recents(context), query).joinToString("\n")).apply()
    }

    fun clearRecents(context: Context) = prefs(context).edit().remove(RECENTS).apply()

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
