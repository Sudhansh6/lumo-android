package com.sudhansh6.lumo

import android.content.Context
import java.util.UUID

/** Local Android execution authority and content-free Pi state for a user-requested website refresh.
 * Source identity and its link generation never cross into the Pi runtime.
 */
internal object MindSourceJobs {
    const val GENERATION = 3L
    const val TRANSPORT_TTL = 120_000L
    const val MAX_AGE = 86_400_000L
    const val CREATED = "connector.mind_created"
    const val ADDED = "connector.mind_added"
    const val UPDATED = "mind.source.updated"

    data class Job(val id: UUID, val created: Long, val added: Long) {
        fun frame(kind: MindCompanionWire.Kind, now: Long) = MindCompanionWire.Wake(
            id.toString(), MindCompanionWire.Scope(GENERATION, created), now + TRANSPORT_TTL,
            MindCompanionWire.Purpose.SOURCE_JOB, kind, MindCompanionWire.Freshness.FRESH)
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
        wake.purpose == MindCompanionWire.Purpose.SOURCE_JOB && wake.scope.generation == GENERATION &&
            wake.scope.revision in (now - MAX_AGE + 1)..now && wake.expiry in (now + 1)..(now + TRANSPORT_TTL)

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
