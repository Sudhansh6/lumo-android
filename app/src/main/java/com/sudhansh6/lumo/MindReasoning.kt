package com.sudhansh6.lumo

import android.content.Context
import java.util.UUID
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** One primary on-device plan boundary. Android's existing egress broker still owns all
 * prompts, models, data grants and provider I/O. Pi gets only phase, stage, clock, and random ID. */
internal object MindReasoning {
    enum class Stage(val kind: MindCompanionWire.Kind) {
        CHAT(MindCompanionWire.Kind.REASON_CHAT),
        CHAT_REPAIR(MindCompanionWire.Kind.REASON_REPAIR),
        HOME_MANUAL(MindCompanionWire.Kind.REASON_HOME_MANUAL),
        HOME_AUTO(MindCompanionWire.Kind.REASON_HOME_AUTO),
        VOICE(MindCompanionWire.Kind.REASON_VOICE),
    }

    data class Plan(val id: UUID, val createdAt: Long, val stage: Stage) {
        fun frame(kind: MindCompanionWire.Kind, now: Long) =
            LocalMindJob.frame(id.toString(), createdAt, MindCompanionWire.Purpose.REASON_JOB, kind, now)
    }

    sealed interface Result<out T> {
        data class Returned<T>(val value: T) : Result<T>
        data object Unavailable : Result<Nothing>
    }

    suspend fun <T> run(
        context: Context, stage: Stage, sources: Set<CloudSource>,
        plan: Plan? = null, stillCurrent: suspend () -> Boolean = { true }, provider: suspend () -> T,
    ): Result<T> {
        val app = context.applicationContext
        suspend fun eligible(): Boolean = withContext(Dispatchers.IO) {
            !app.phoneLocked() && stillCurrent() && runCatching { CloudEgress.gate.requireSources(sources) }.isSuccess
        }
        return runAuthorized(app, stage, plan, ::eligible, provider)
    }

    /** Live audio has a distinct existing grant; never substitute Chat's text-consent category. */
    suspend fun startVoice(context: Context, authorized: () -> Boolean, connect: () -> Unit): Result<Unit> {
        val app = context.applicationContext
        return runAuthorized(app, Stage.VOICE, null,
            { !app.phoneLocked() && authorized() }, { connect() })
    }

    private suspend fun <T> runAuthorized(
        app: Context, stage: Stage, plan: Plan?, eligible: suspend () -> Boolean, provider: suspend () -> T,
    ): Result<T> {
        if (!eligible()) return Result.Unavailable
        val resolved = plan ?: Plan(UUID.randomUUID(), System.currentTimeMillis(), stage)
        if (resolved.stage != stage) return Result.Unavailable
        val lane = if (stage == Stage.HOME_AUTO) MindAdmission.Lane.ROUTINE else MindAdmission.Lane.INTERACTIVE
        return MindDeviceRuntime.withLocalLease(app) {
            val (client, trigger) = when (stage) {
                Stage.CHAT, Stage.CHAT_REPAIR -> MindBackbone.Client.AGENT to MindBackbone.Trigger.REQUEST
                Stage.VOICE -> MindBackbone.Client.VOICE to MindBackbone.Trigger.REQUEST
                Stage.HOME_MANUAL -> MindBackbone.Client.HOME to MindBackbone.Trigger.REQUEST
                Stage.HOME_AUTO -> MindBackbone.Client.HOME to MindBackbone.Trigger.AUTOMATIC
            }
            val trace = MindBackbone.Origin(client, setOf(trigger))
            execute(resolved, System::currentTimeMillis, eligible, { MindDeviceRuntime.localJobStep(app, it, lane, trace) }, provider)
        }
    }

    /** Unknown claims are deliberately not retried. Only a fresh, verified Pi permit can run a stage. */
    internal suspend fun <T> execute(
        plan: Plan, now: () -> Long, eligible: suspend () -> Boolean,
        step: suspend (MindCompanionWire.Wake) -> MindCompanionWire.Outcome?,
        provider: suspend () -> T,
    ): Result<T> {
        if (!eligible() || !live(plan, now())) return Result.Unavailable
        val disposition = withTimeoutOrNull(7_000L) { step(plan.frame(plan.stage.kind, now())) }
        if (disposition != MindCompanionWire.Outcome.REASON_PERMIT) return Result.Unavailable
        var terminal = MindCompanionWire.Kind.REASON_INTERRUPTED
        try {
            if (!eligible() || !live(plan, now())) return Result.Unavailable
            val result = provider()
            terminal = MindCompanionWire.Kind.REASON_RETURNED
            return Result.Returned(result)
        } finally {
            // Delivery can fail while locked, stopping, or after a renderer failure. A claimed row
            // still denies repeats. Don't delay older streams on a long reconnect at completion.
            withContext(NonCancellable) {
                withTimeoutOrNull(1500L) {
                    try { if (live(plan, now())) step(plan.frame(terminal, now())) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { LumoLog.record(LogEvent.MIND_OP_FAILED) }
                }
            }
        }
    }

    fun backgroundPlan(owner: String, createdAt: Long): Plan {
        // Domain-separate from its parent Home job; retries of that same job get the same child ID.
        val digest = MessageDigest.getInstance("SHA-256").digest("lumo-home-reasoning:$owner:$createdAt".toByteArray())
        digest[6] = ((digest[6].toInt() and 0x0f) or 0x40).toByte()
        digest[8] = ((digest[8].toInt() and 0x3f) or 0x80).toByte()
        val bytes = ByteBuffer.wrap(digest)
        return Plan(UUID(bytes.long, bytes.long), createdAt, Stage.HOME_AUTO)
    }

    /** WorkManager retries inherit the first attempted time. New periodic cycles reset attempts.
     * On a missing or expired durable checkpoint, supply a plan that can never authorize I/O. */
    suspend fun workerPlan(context: Context, id: UUID, attempts: Int, origin: UsageOrigin): Plan = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences("mind_reason_workers", Context.MODE_PRIVATE)
        val key = id.toString()
        val now = System.currentTimeMillis()
        val started = if (attempts != 0) prefs.getLong(key, 0L) else {
            val edit = prefs.edit()
            for ((k, value) in prefs.all) if (value is Long && now - value >= LocalMindJob.MAX_AGE) edit.remove(k)
            if (edit.putLong(key, now).commit()) now else 0L
        }
        backgroundPlan(key, started).copy(stage = homeStage(origin))
    }

    fun homeStage(origin: UsageOrigin) = if (origin == UsageOrigin.USER) Stage.HOME_MANUAL else Stage.HOME_AUTO

    private fun live(plan: Plan, now: Long) = plan.createdAt > 0 && plan.createdAt in (now - 599_999L)..now
}
