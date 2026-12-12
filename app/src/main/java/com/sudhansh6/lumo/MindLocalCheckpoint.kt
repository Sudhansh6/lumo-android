package com.sudhansh6.lumo

import android.content.Context
import kotlinx.coroutines.runBlocking
import java.util.Locale

/** First local Mind input. No model transport, provider actions, access grants, or background transcript. */
internal object MindLocalCheckpoint {
    /** A bounded explicit local intent. Free-form and action requests keep the normal routing path. */
    fun receiptQuery(input: String): Boolean {
        if (input.length > 90) return false
        val text = input.trim().trimEnd('?', '.', '!').lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
        return text in setOf("what did the mind do", "what did lumo's mind do", "what did lumo’s mind do",
            "show mind activity", "show mind workflow runs")
    }

    fun reconcile(context: Context) {
        if (context.phoneLocked() || TestData.shown(context)) return
        runCatching {
            val store = UiConfigStore.shared(context.filesDir)
            val snapshot = runBlocking { store.load() }
            if (snapshot.config.nativeNoticeWorkflows.isEmpty() || context.phoneLocked()) return
            MindWork.enqueue(context, MindWorkContract.Event.HOME, snapshot.revision)
        }
    }

    /** Same evaluator Home uses, now executed only after the on-device Mind has admitted the job. */
    suspend fun runAdmittedHomeReview(context: Context, revision: Long): Boolean {
        val snapshot = UiConfigStore.shared(context.filesDir).load()
        if (snapshot.revision != revision || snapshot.config.nativeNoticeWorkflows.isEmpty() || context.phoneLocked()) return false
        NativeNoticeWorkflowDevice.results(context, snapshot.config.nativeNoticeWorkflows, snapshot.config,
            System.currentTimeMillis(), inspect = NativeNoticeWorkflowDevice.Inspect(
                WorkflowReceipts.Origin.MIND_BACKGROUND, snapshot.revision))
        return !context.phoneLocked() && UiConfigStore.shared(context.filesDir).state.value.revision == revision
    }

    fun summary(context: Context): String {
        if (context.phoneLocked()) return "Unlock this phone to see Mind activity."
        val snapshot = UiConfigStore.shared(context.filesDir).state.value
        val scopes = snapshot.config.nativeNoticeWorkflows.mapNotNull { (pkg, rule) ->
            if (NativeNoticeWorkflowDevice.installation(context, pkg) == rule.installedAt)
                NativeNoticeWorkflowDevice.receiptScope(pkg, rule) else null
        }.toSet()
        val receipt = WorkflowReceipts.recent(context.filesDir, scopes, System.currentTimeMillis())
            .firstOrNull { (_, row) -> row.origin == WorkflowReceipts.Origin.MIND_BACKGROUND &&
                row.configRevision == snapshot.revision }?.second
        if (context.phoneLocked()) return "Unlock this phone to see Mind activity."
        val latest = MindWork.latest(context).firstOrNull()?.first
        val activity = latest?.let { " Latest work recorded on this phone: ${it.label}." }.orEmpty()
        val refresh = MindSourceJobs.latest(context)?.let { " ${it.label}" }.orEmpty()
        val homeState = runCatching { LauncherMaintenance(java.io.File(context.filesDir, "agents")).state() }.getOrNull()
        val home = homeState?.mindAppliedAt?.takeIf { LocalMindJob.live(it, System.currentTimeMillis()) }
            ?.let {
                " The Mind completed a background Home update." +
                    if (homeState?.quietBackoff == true) " It is spacing out routine source checks after several quiet runs." else ""
            }.orEmpty()
        if (context.phoneLocked()) return "Unlock this phone to see Mind activity."
        val memories = MindMemoryJobs.latest(context)?.let { " $it" }.orEmpty()
        return (when (receipt?.state) {
            WorkflowReceipts.State.EVALUATED -> "The Mind checked active notifications locally. " +
                "${receipt.metrics.eligible} of ${receipt.metrics.active} matched your Home rule. No model was called."
            WorkflowReceipts.State.UNAVAILABLE -> "The Mind couldn't verify an active notification snapshot."
            WorkflowReceipts.State.OVER_LIMIT -> "The Mind skipped a notification check because the snapshot exceeded its limit."
            WorkflowReceipts.State.SOURCE_CHANGED -> "The Mind stopped a notification check because the source changed."
            null -> "No recent background Mind check for an enabled notification workflow."
        }) + activity + refresh + home + memories
    }
}
