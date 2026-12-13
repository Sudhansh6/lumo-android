package com.sudhansh6.lumo

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** A single local organizer lane shared by Settings, Chat, offline Voice and the nightly schedule. */
internal object MindMemoryJobs {
    private const val WORK = "mind-organize-memories"
    private const val PREFS = "mind_memory_job"
    const val AT = "request_at"
    const val EPOCH = "learning_epoch"
    private val requestPhrases = setOf("review memories", "review my memories", "review memories now")
    fun isReviewRequest(text: String): Boolean =
        text.length <= 64 && MindLearning.normalize(text.trim().trimEnd('?', '.', '!')) in requestPhrases

    fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun epoch(context: Context) = prefs(context).getLong(EPOCH, 0)
    fun revoke(context: Context) {
        // Called inside the existing mutation lock. The marker survives a later re-enable.
        check(prefs(context).edit().putLong(EPOCH, epoch(context) + 1L).commit())
    }

    suspend fun requestFromClient(context: Context): String = withContext(Dispatchers.IO) {
        if (context.phoneLocked() || TestData.shown(context)) return@withContext "Memory review isn’t available here."
        if (MindFiles.learningPaused(context.filesDir)) return@withContext "Learning is paused."
        if (enqueue(context, nightly = false)) "Memory review queued. Check Mind activity for the result."
        else "Couldn’t queue a memory review."
    }

    suspend fun enqueueNightly(context: Context): Boolean =
        MindFiles.learningPaused(context.filesDir) || enqueue(context, nightly = true)

    private suspend fun enqueue(context: Context, nightly: Boolean): Boolean {
        val app = context.applicationContext
        return try {
            val request = OneTimeWorkRequestBuilder<MindMemoryJobWorker>()
                // Preserve the nightly charging policy throughout a resumed review, not just at initial admission.
                .setConstraints(Constraints.Builder().setRequiresCharging(nightly).build())
                .setInputData(workDataOf(AT to System.currentTimeMillis(), EPOCH to epoch(app), "mind_nightly" to nightly))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS).build()
            WorkManager.getInstance(app).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, request).await()
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            LumoLog.record(LogEvent.MIND_OP_FAILED, failure = failure)
            false
        }
    }

    fun latest(context: Context): String? {
        if (context.phoneLocked()) return null
        val p = prefs(context)
        if (!LocalMindJob.live(p.getLong("reviewed_at", 0L), System.currentTimeMillis())) return null
        return "The Mind completed a local memory review."
    }
}

class MindMemoryJobWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        val at = inputData.getLong(MindMemoryJobs.AT, 0)
        val grant = inputData.getLong(MindMemoryJobs.EPOCH, -1)
        if (!LocalMindJob.live(at, System.currentTimeMillis()) || grant < 0) return@withContext Result.success()
        if (app.phoneLocked()) return@withContext Result.retry()
        MindDeviceRuntime.withLocalLease(app) { runReview(app, at, grant) }
    }

    private suspend fun runReview(app: Context, at: Long, grant: Long): Result {
        val p = MindMemoryJobs.prefs(app)
        val key = id.toString()
        val purpose = MindCompanionWire.Purpose.MEMORY_JOB
        fun frame(kind: MindCompanionWire.Kind) = LocalMindJob.frame(key, at, purpose, kind, System.currentTimeMillis())
        val previous = if (p.getString("stamped", null) == key) p.getString("terminal", null)
            ?.let { kind -> MindCompanionWire.Kind.entries.firstOrNull { it.name == kind } } else null
        return when (val done = MindReviewRun.execute(previous,
            unlocked = { !app.phoneLocked() },
            eligible = { grant == MindMemoryJobs.epoch(app) && !MindFiles.learningPaused(app.filesDir) },
            step = {
                val trigger = if (inputData.getBoolean("mind_nightly", false)) MindBackbone.Trigger.SCHEDULED
                    else MindBackbone.Trigger.REVIEW
                MindDeviceRuntime.localJobStep(app, frame(it), trace = MindBackbone.Origin(MindBackbone.Client.LEARNING, setOf(trigger)))
            },
            review = { MindRuntime.reviewForJob(app, grant) != null },
            checkpoint = { p.edit().putString("stamped", key).putString("terminal", it.name).commit() })) {
            MindReviewRun.Result.RETRY -> Result.retry()
            MindReviewRun.Result.INVALID -> Result.failure()
            MindReviewRun.Result.REVIEWED, MindReviewRun.Result.SKIPPED -> {
                if (done == MindReviewRun.Result.REVIEWED &&
                    !p.edit().putLong("reviewed_at", System.currentTimeMillis()).commit()) return Result.retry()
                MindRuntime.refresh()
                LumoBus.publish("mind.changed")
                Result.success()
            }
        }
    }
}

internal object MindReviewRun {
    enum class Result { RETRY, INVALID, REVIEWED, SKIPPED }
    private val reviewed = MindCompanionWire.Kind.MEMORY_REVIEWED
    private val skipped = MindCompanionWire.Kind.MEMORY_SKIPPED

    suspend fun execute(
        previous: MindCompanionWire.Kind?,
        unlocked: () -> Boolean,
        eligible: () -> Boolean,
        step: suspend (MindCompanionWire.Kind) -> MindCompanionWire.Outcome?,
        review: suspend () -> Boolean,
        checkpoint: (MindCompanionWire.Kind) -> Boolean,
    ): Result {
        if (previous != null && previous !in setOf(reviewed, skipped)) return Result.INVALID
        if (!unlocked()) return Result.RETRY
        val first = step(MindCompanionWire.Kind.MEMORY_BEGIN) ?: return Result.RETRY
        if (!unlocked()) return Result.RETRY
        val terminal = when (first) {
            MindCompanionWire.Outcome.RUN_LOCAL -> {
                previous ?: run {
                    val result = if (!eligible()) skipped
                    else if (review()) reviewed else return Result.RETRY
                    if (!checkpoint(result)) return Result.RETRY
                    result
                }
            }
            MindCompanionWire.Outcome.MEMORY_REVIEWED, MindCompanionWire.Outcome.MEMORY_SKIPPED ->
                previous?.takeIf { it.name == first.name } ?: return Result.INVALID
            else -> return Result.INVALID
        }
        if (!unlocked()) return Result.RETRY
        if (first == MindCompanionWire.Outcome.RUN_LOCAL && step(terminal)?.name != terminal.name) return Result.RETRY
        if (!unlocked()) return Result.RETRY
        return if (terminal == reviewed) Result.REVIEWED else Result.SKIPPED
    }
}
