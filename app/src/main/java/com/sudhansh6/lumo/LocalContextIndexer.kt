package com.sudhansh6.lumo

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Process
import androidx.core.content.ContextCompat
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.round

/** Local-only summaries derived from system usage stats and a cached coarse network location. */
internal object LocalContextIndexRules {
    const val APP_SESSION_RETENTION_MS = 24L * 60 * 60 * 1_000
    const val LOCATION_RETENTION_MS = 24L * 60 * 60 * 1_000

    fun appSession(packageName: String, ownPackage: String, label: String, lastUsed: Long, foregroundMs: Long, nowMillis: Long): IndexedSearchHit? {
        if (packageName.isBlank() || packageName == ownPackage || label.isBlank()) return null
        if (lastUsed !in (nowMillis - APP_SESSION_RETENTION_MS)..nowMillis) return null
        val minutes = (foregroundMs.coerceAtLeast(0) / 60_000L).coerceAtMost(24 * 60)
        val date = DateFormat.getDateTimeInstance().format(Date(lastUsed))
        return IndexedSearchHit(
            SearchHit("app_session:$packageName", label, "Last active $date · Foreground ${minutes} min (24h)", "app_session", "usage/$packageName"),
            lastUsed
        )
    }

    /** A roughly 10 km grid label; raw coordinates are never returned or persisted. */
    fun coarsePlaceLabel(latitude: Double, longitude: Double): String? {
        if (!latitude.isFinite() || !longitude.isFinite() || latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
        val coarseLat = round(latitude * 10.0) / 10.0
        val coarseLon = round(longitude * 10.0) / 10.0
        return "Approximate area ${"%.1f".format(Locale.US, coarseLat)}, ${"%.1f".format(Locale.US, coarseLon)}"
    }
}

internal object LocalContextIndexer {
    fun catchUp(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        val app = context.applicationContext
        indexAppSessions(app, nowMillis)
        indexCoarsePlace(app, nowMillis)
    }

    private fun indexAppSessions(context: Context, nowMillis: Long) {
        if (!hasUsageAccess(context)) {
            SearchIndex.replaceSource(context, "app_session", emptyList())
            return
        }
        val manager = context.getSystemService(UsageStatsManager::class.java) ?: return
        val stats = runCatching {
            manager.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                nowMillis - LocalContextIndexRules.APP_SESSION_RETENTION_MS,
                nowMillis
            )
        }.getOrNull() ?: return
        val entries = stats.asSequence()
            .filter { it.lastTimeUsed in (nowMillis - LocalContextIndexRules.APP_SESSION_RETENTION_MS)..nowMillis }
            .groupBy { it.packageName }
            .asSequence()
            .mapNotNull { (packageName, intervals) ->
                val latest = intervals.maxByOrNull { it.lastTimeUsed } ?: return@mapNotNull null
                val label = runCatching {
                    context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(packageName, 0)).toString()
                }.getOrNull().orEmpty()
                LocalContextIndexRules.appSession(
                    packageName, context.packageName, label, latest.lastTimeUsed,
                    intervals.sumOf { it.totalTimeInForeground }, nowMillis
                )
            }
            .sortedByDescending { it.updatedAt }
            .take(40)
            .toList()
        SearchIndex.replaceSource(context, "app_session", entries)
    }

    private fun indexCoarsePlace(context: Context, nowMillis: Long) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            SearchIndex.replaceSource(context, "place", emptyList())
            return
        }
        val location = runCatching {
            context.getSystemService(LocationManager::class.java)?.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        }.getOrNull()
        val place = location?.takeIf { nowMillis - it.time in 0..LocalContextIndexRules.LOCATION_RETENTION_MS }
            ?.let { LocalContextIndexRules.coarsePlaceLabel(it.latitude, it.longitude) }
        val entries = place?.let {
            listOf(IndexedSearchHit(SearchHit("place:coarse", "Approximate place", it, "place", "local/place"), 0L))
        }.orEmpty()
        SearchIndex.replaceSource(context, "place", entries)
    }

    private fun hasUsageAccess(context: Context): Boolean = runCatching {
        val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
        appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)
}
