package com.sudhansh6.lumo

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Durable Android ingress for bounded, real app events. Data is allowed by type, never copied from an app payload. */
internal object MindWorkContract {
    const val TTL_MS = 600_000L
    private const val WINDOW_MS = 300_000L

    enum class Event(val label: String, val wire: MindCompanionWire.Kind) {
        HOME("Home notification review", MindCompanionWire.Kind.HOME_REVIEW),
        SOURCES("Source refresh", MindCompanionWire.Kind.SOURCE_REFRESH),
        CHAT("Reviewed launcher edit", MindCompanionWire.Kind.CHAT_EDIT)
    }

    fun build(event: Event, revision: Long, occurredAt: Long): MindCompanionWire.Wake? {
        if (revision !in 1..9_007_199_254_740_991L || occurredAt < WINDOW_MS || occurredAt > Long.MAX_VALUE - TTL_MS) return null
        val bucket = occurredAt / WINDOW_MS
        val id = MessageDigest.getInstance("SHA-256").digest("lumo-work-v1:${event.name}:$revision:$bucket".toByteArray())
        // Explicit application UUID namespace. Format must match the shared wire; no raw identifiers in it.
        id[6] = ((id[6].toInt() and 0x0f) or 0x40).toByte()
        id[8] = ((id[8].toInt() and 0x3f) or 0x80).toByte()
        val b = ByteBuffer.wrap(id)
        val occurrence = UUID(b.long, b.long).toString()
        val start = bucket * WINDOW_MS
        return MindCompanionWire.Wake(occurrence, MindCompanionWire.Scope(MindDeviceRuntime.WORK_GENERATION, revision),
            start + TTL_MS, MindCompanionWire.Purpose.APP_WORK, event.wire, MindCompanionWire.Freshness.FRESH)
    }
}

internal object MindWork {
    private const val PREFS = "mind_work_summary"
    private const val KEEP_MS = 3 * 24 * 60 * 60_000L

    fun enqueue(context: Context, event: MindWorkContract.Event, revision: Long) {
        if (context.phoneLocked()) return
        val now = System.currentTimeMillis()
        val admitted = MindWorkContract.build(event, revision.coerceAtLeast(1), now) ?: return
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getString("${event.name}_occurrence", null) == admitted.occurrence) return
        runCatching {
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork("mind-work:${admitted.occurrence}",
                ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<MindWorkWorker>()
                    .setInputData(workDataOf("event" to event.name, "revision" to admitted.scope.revision, "at" to now))
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS).build())
        }.onFailure { LumoLog.record(LogEvent.MIND_DEVICE_RUNTIME_FAILED, failure = it) }
    }

    @Synchronized
    fun publish(context: Context, event: MindWorkContract.Event, at: Long, occurrence: String): Boolean {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (at < p.getLong(event.name, 0)) return true
        return p.edit().putLong(event.name, at).putString("${event.name}_occurrence", occurrence).commit().also {
            if (it) LumoBus.publish("mind.work.updated")
        }
    }

    fun latest(context: Context, now: Long = System.currentTimeMillis()): List<Pair<MindWorkContract.Event, Long>> {
        if (context.phoneLocked()) return emptyList()
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return MindWorkContract.Event.entries.mapNotNull { event ->
            p.getLong(event.name, 0).takeIf { it in (now - KEEP_MS)..now && it > 0 }?.let { event to it }
        }.sortedByDescending { it.second }
    }
}

class MindWorkWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val event = MindWorkContract.Event.entries.firstOrNull { it.name == inputData.getString("event") } ?: return Result.failure()
        val at = inputData.getLong("at", 0)
        val wake = MindWorkContract.build(event, inputData.getLong("revision", 0), at) ?: return Result.failure()
        val app = applicationContext
        val now = System.currentTimeMillis()
        if (at > now || wake.expiry <= now) return Result.success()
        if (app.phoneLocked()) return Result.retry()
        return if (MindDeviceRuntime.admitWork(app, wake)) {
            withContext(Dispatchers.IO) {
                if (app.phoneLocked()) return@withContext Result.retry()
                if (event == MindWorkContract.Event.HOME && !MindLocalCheckpoint.runAdmittedHomeReview(app, wake.scope.revision))
                    return@withContext Result.success() // A revoked or changed rule must not be evaluated.
                if (MindWork.publish(app, event, at, wake.occurrence)) Result.success() else Result.retry()
            }
        } else Result.retry()
    }
}
