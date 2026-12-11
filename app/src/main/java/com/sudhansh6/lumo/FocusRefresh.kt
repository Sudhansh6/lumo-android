package com.sudhansh6.lumo

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Identity is intentionally per tap, not just per title: an obsolete callback cannot update a replacement run. */
internal class FocusRefreshRun(val focus: Focus, val savedOnly: Boolean) {
    fun matches(other: Focus) = focus.id == other.id && focus.createdAt == other.createdAt && focus.title == other.title
}

internal data class FocusRefreshStatus(
    val run: FocusRefreshRun, val active: Boolean = true, val stage: String? = "Waiting to check saved copies",
    val coverage: String? = null, val local: String? = null, val sync: String? = null
)

/** Separate the automatic saved-copy check from a user-requested refresh. Hide all source details while locked. */
internal data class FocusCollectionStatus(val title: String, val detail: String? = null)

internal fun focusCollectionStatus(
    model: FocusModel?, unlocked: Boolean, automatic: Boolean,
    manual: FocusRefreshStatus?, today: java.time.LocalDate,
): FocusCollectionStatus = when {
    !unlocked -> FocusCollectionStatus("Unlock to see this focus")
    manual?.active == true -> FocusCollectionStatus(
        "Refreshing this focus",
        listOfNotNull(manual.stage, manual.sync).joinToString(" · ").ifBlank { null },
    )
    !automatic -> FocusCollectionStatus("Automatic collection is off", "Use Refresh to check saved copies.")
    model?.unavailable == true -> FocusCollectionStatus("Couldn’t check saved copies", "Try Refresh again.")
    model == null || model.gathering -> FocusCollectionStatus("Checking saved copies…")
    else -> {
        val title = if (model.items.isEmpty() && model.maybe.isEmpty()) "No related items found in saved copies" else model.summary(today)
        FocusCollectionStatus(title, model.localCoverage ?: if (FocusCollection.broadTitle(model.focus.title))
            "Add a named topic in Includes to look beyond kept items." else null)
    }
}

/** Process-only. Status contains no provider payloads; no source data is written to disk or sent on the bus. */
internal class FocusRefreshes {
    private val mutable = MutableStateFlow<Map<String, FocusRefreshStatus>>(emptyMap())
    val state = mutable.asStateFlow()
    private val jobs = mutableMapOf<String, Job>()

    @Synchronized fun start(scope: CoroutineScope, focus: Focus, savedOnly: Boolean, work: suspend (FocusRefreshRun) -> Unit) {
        if (mutable.value[focus.id]?.let { it.active && it.run.matches(focus) } == true) return
        val run = FocusRefreshRun(focus, savedOnly)
        forget(focus.id)
        mutable.value += focus.id to FocusRefreshStatus(run)
        val job = scope.launch(UsageOrigin.USER, start = CoroutineStart.LAZY) {
            try { work(run) } finally { finish(run) }
        }
        jobs[focus.id] = job
        job.start()
    }

    fun current(run: FocusRefreshRun) = mutable.value[run.focus.id]?.run === run

    @Synchronized fun update(run: FocusRefreshRun, change: (FocusRefreshStatus) -> FocusRefreshStatus) {
        val old = mutable.value[run.focus.id] ?: return
        if (old.active && old.run === run) mutable.value += run.focus.id to change(old)
    }

    @Synchronized private fun finish(run: FocusRefreshRun) {
        if (!current(run)) return
        jobs.remove(run.focus.id)
        update(run) { it.copy(active = false, stage = null) }
    }

    @Synchronized fun discard(run: FocusRefreshRun) { if (current(run)) forget(run.focus.id) }

    @Synchronized fun forget(id: String) {
        mutable.value -= id
        jobs.remove(id)?.cancel()
    }

    @Synchronized fun retain(focuses: List<Focus>) {
        mutable.value.values.filter { status -> focuses.none(status.run::matches) }.forEach { forget(it.run.focus.id) }
    }

    @Synchronized fun invalidate(source: String?) {
        for ((id, old) in mutable.value) {
            if (source == null || !old.active) forget(id) else update(old.run) {
                // Syncing can itself invalidate a grant. Keep its observer, but never show stale coverage or totals.
                it.copy(coverage = null, local = it.local?.let { "Saved copies changed since the last check" })
            }
        }
    }
}

/** Own tasks and tasks projected from a matched record are not additional evidence. Compare membership, not rank. */
internal data class FocusMatches(val matched: Set<String>, val maybe: Set<String>) {
    fun summary(before: FocusMatches?) = "${matched.size} matched · ${maybe.size} maybe related" +
        if (this == before) " · No change to matches" else ""

    companion object {
        fun from(model: FocusModel?) = model?.takeUnless { it.gathering || it.unavailable }?.let { m ->
            fun ids(rows: List<FocusItem>) = rows.filterNot { it.kind == FocusKind.TODO || it.source == "own" }.mapTo(hashSetOf()) { it.id }
            FocusMatches(ids(m.items), ids(m.maybe))
        }
    }
}

/** Keep independent, previously visible records during a connector grant transition. Never retain its rows,
 * reference bridges, or a date/profile/photo inferred from a now-withdrawn record. */
internal fun FocusModel.withoutSource(source: String): FocusModel {
    fun affected(row: FocusItem) = row.source == source || source == "notes" && row.source in setOf("note", "voice", "video") ||
        row.citation?.item?.supportingSource == source
    if (items.none(::affected) && maybe.none(::affected))
        return if (localCoverage == null) this else copy(localCoverage = null, gathering = true)
    fun safe(row: FocusItem) = !affected(row) && row.kind != FocusKind.PHOTO
    val safeProfile = profile?.takeIf { it.edited } ?: FocusProfiles.local(focus.title, FocusSources.terms(focus.title))
    return FocusModel(focus, gathering = true, items = items.filter(::safe), maybe = maybe.filter(::safe), profile = safeProfile)
}

/** A second ranking pass may learn new grounded aliases. Re-query canonical records only if the effective lookup changed. */
internal suspend fun collectFocusPasses(profile: FocusProfile, base: FocusTerms, discover: Boolean,
    shared: suspend (List<String>) -> List<FocusItem>, gather: suspend (FocusProfile, List<FocusItem>) -> FocusModel): FocusModel {
    val aliases = profile.sharedAliases(base)
    val rows = shared(aliases)
    val initial = gather(profile, rows)
    val expanded = FocusProfiles.expandFromEvidence(profile, initial.items)
    if (expanded == profile) return initial
    val nextAliases = expanded.sharedAliases(base)
    return gather(expanded, if (discover && nextAliases != aliases) shared(nextAliases) else rows)
}

/** Only the two scan calls acquire the collection mutex. A stalled provider never blocks another Focus or an edit. */
internal suspend fun performFocusRefresh(savedOnly: Boolean, canSync: suspend () -> Boolean, scan: suspend (allowCloud: Boolean) -> Unit,
    syncStatus: (String) -> Unit, refreshSources: suspend ((String) -> Unit) -> Boolean) {
    scan(!savedOnly)
    if (savedOnly) return
    if (!canSync()) {
        syncStatus("Connected sources were not refreshed in manual mode")
        return
    }
    val fresh = refreshSources(syncStatus)
    if (fresh && canSync()) scan(true)
}
