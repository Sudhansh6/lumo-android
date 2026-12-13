package com.sudhansh6.lumo

import android.content.Context
import java.util.UUID

/** Local Android execution authority and content-free Pi state for a user-requested website refresh.
 * Source identity and its link generation never cross into the Pi runtime.
 */
internal object MindSourceJobs {
    const val GENERATION = LocalMindJob.GENERATION
    const val TRANSPORT_TTL = LocalMindJob.TRANSPORT_TTL
    const val MAX_AGE = LocalMindJob.MAX_AGE
    const val CREATED = "connector.mind_created"
    const val ADDED = "connector.mind_added"
    const val ROUTINE = "connector.mind_routine"
    const val UPDATED = "mind.source.updated"

    data class Job(val id: UUID, val created: Long, val added: Long, val routine: Boolean = false) {
        fun frame(kind: MindCompanionWire.Kind, now: Long) =
            LocalMindJob.frame(id.toString(), created, MindCompanionWire.Purpose.SOURCE_JOB, kind, now)
    }

    enum class Phase(val label: String, val completion: MindCompanionWire.Kind?) {
        RUNNING("Mind is refreshing a website.", null),
        SYNCED("Mind refreshed a website.", MindCompanionWire.Kind.SOURCE_SYNCED),
        BLOCKED("Mind paused a website refresh for sign-in.", MindCompanionWire.Kind.SOURCE_BLOCKED),
        FAILED("Mind couldn’t refresh a website.", MindCompanionWire.Kind.SOURCE_FAILED),
        SKIPPED("Mind stopped a website refresh when the source changed.", MindCompanionWire.Kind.SOURCE_SKIPPED);
        val receipt get() = completion?.let { MindCompanionWire.Outcome.valueOf(it.name) }

        companion object {
            fun from(state: WebSourceState): Phase? = when (state) {
                WebSourceState.SYNCED -> SYNCED
                WebSourceState.NEEDS_SIGN_IN -> BLOCKED
                WebSourceState.FAILED -> FAILED
                else -> null
            }
        }
    }

    fun accepts(wake: MindCompanionWire.Wake, now: Long): Boolean =
        wake.purpose == MindCompanionWire.Purpose.SOURCE_JOB && LocalMindJob.accepts(wake, now)

    fun valid(job: Job, now: Long): Boolean = job.created in (now - MAX_AGE + 1)..now && job.added in 1..job.created
    fun matches(job: Job, source: WebSource?): Boolean = source?.addedAt == job.added

    /** Index completion is recorded in the exact source row before the Pi completion message.
     * A retry after that commit advances Pi without issuing a second browser read.
     */
    fun stamp(source: WebSource, job: Job?, phase: Phase?): WebSource =
        if (job == null || !matches(job, source) || phase?.completion == null) source
        else source.copy(mindRefreshJob = job.id.toString(), mindRefreshResult = phase.name)

    fun saved(source: WebSource?, job: Job): Phase? =
        if (source == null || !matches(job, source) || source.mindRefreshJob != job.id.toString()) null
        else Phase.entries.firstOrNull { it.completion != null && it.name == source.mindRefreshResult }

    enum class Run { COMPLETED, RETRY, REJECTED }

    /** A live source effect runs only once its exact job is admitted. On restart the source
     * row resolves the commit-to-receipt gap, even if the Pi step was never sent. */
    suspend fun execute(
        job: Job, now: () -> Long, unlocked: () -> Boolean, current: () -> WebSource?,
        step: suspend (MindCompanionWire.Wake) -> MindCompanionWire.Outcome?,
        publish: (Phase) -> Boolean, read: suspend () -> Unit,
    ): Run {
        val started = now()
        if (!valid(job, started)) return Run.COMPLETED
        if (!unlocked()) return Run.RETRY
        val admission = step(job.frame(MindCompanionWire.Kind.SOURCE_BEGIN, started)) ?: return Run.RETRY
        if (!unlocked()) return Run.RETRY
        if (admission != MindCompanionWire.Outcome.RUN_LOCAL) {
            val done = Phase.entries.firstOrNull { it.receipt == admission } ?: return Run.REJECTED
            return if (publish(done)) Run.COMPLETED else Run.RETRY
        }
        val source = current()
        val terminal = if (!matches(job, source)) Phase.SKIPPED else saved(source, job) ?: run {
            if (!publish(Phase.RUNNING) || !unlocked()) return Run.RETRY
            read()
            if (!unlocked()) return Run.RETRY
            val updated = current()
            if (!matches(job, updated)) Phase.SKIPPED else saved(updated, job) ?: return Run.RETRY
        }
        if (!unlocked()) return Run.RETRY
        val completion = terminal.completion ?: return Run.REJECTED
        return if (step(job.frame(completion, now())) == terminal.receipt && unlocked() && publish(terminal)) Run.COMPLETED
            else Run.RETRY
    }

    // A content-free native projection for the launcher clients; it is not a work queue or grant.
    @Synchronized
    fun publish(context: Context, job: Job, phase: Phase): Boolean {
        if (context.phoneLocked()) return false
        val p = context.getSharedPreferences("mind_source_job_view", Context.MODE_PRIVATE)
        if (p.getLong("at", 0) > job.created) return true
        return p.edit().putLong("at", job.created).putString("phase", phase.name).commit().also {
            if (it) LumoBus.publish(UPDATED)
        }
    }

    fun latest(context: Context): Phase? {
        if (context.phoneLocked()) return null
        val p = context.getSharedPreferences("mind_source_job_view", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (p.getLong("at", 0) !in (now - MAX_AGE + 1)..now) return null
        return Phase.entries.firstOrNull { it.name == p.getString("phase", null) }
    }
}
