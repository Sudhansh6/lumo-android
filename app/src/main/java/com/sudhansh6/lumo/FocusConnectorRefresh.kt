package com.sudhansh6.lumo

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

internal enum class FocusSyncStep(val label: String) {
    READY("checking"), QUEUED("queued"), RUNNING("refreshing"), FRESH("refreshed"),
    AUTH("sign-in required"), RETRY("waiting to retry"), FAILED("failed"), UNAVAILABLE("unavailable"), STALE("not refreshed")
}

/** A local grant fingerprint and the last successful read. No titles, addresses or provider errors leave this adapter. */
internal data class FocusConnectorSource(val id: String, val grant: String, val synced: Long, val step: FocusSyncStep) {
    fun canRun(expected: String, retry: Boolean = false) = grant == expected && synced > 0 &&
        (step == FocusSyncStep.READY || retry && step in setOf(FocusSyncStep.FAILED, FocusSyncStep.RETRY))

    fun finished(current: FocusConnectorSource?, succeeded: Boolean): FocusSyncStep = when {
        current == null || current.grant != grant -> FocusSyncStep.UNAVAILABLE
        current.step == FocusSyncStep.AUTH -> FocusSyncStep.AUTH
        !succeeded || current.step == FocusSyncStep.FAILED -> FocusSyncStep.FAILED
        current.step == FocusSyncStep.READY && current.synced > synced -> FocusSyncStep.FRESH
        else -> FocusSyncStep.STALE
    }

    fun retry(current: FocusConnectorSource?) = when {
        current == null || current.grant != grant -> FocusSyncStep.UNAVAILABLE
        current.step == FocusSyncStep.AUTH -> FocusSyncStep.AUTH
        else -> FocusSyncStep.RETRY
    }

    companion object {
        private fun key(parts: List<String>) = WebHash.short(parts.joinToString("") { "${it.length}:$it" })

        fun web(w: WebSource): FocusConnectorSource? {
            if (!WebMessages.listUrl(w.url) || w.id != WebSourceIds.forUrl(w.url)) return null
            val step = when {
                AskEvidenceScope.web(w) != null -> FocusSyncStep.READY
                w.state == WebSourceState.NEEDS_SIGN_IN -> FocusSyncStep.AUTH
                w.state == WebSourceState.FAILED -> FocusSyncStep.FAILED
                w.state == WebSourceState.WAITING_FOR_NETWORK -> FocusSyncStep.RETRY
                w.lastSyncAt > 0 && (w.state == WebSourceState.SYNCING ||
                    w.refreshInProgress(System.currentTimeMillis(), SourceRegistry.STALE_SYNC_MS)) -> FocusSyncStep.RUNNING
                else -> FocusSyncStep.UNAVAILABLE
            }
            return FocusConnectorSource(w.id, key(listOf(w.id, w.addedAt.toString())), w.lastSyncAt, step)
        }

        fun mail(a: EmailAccount): FocusConnectorSource? {
            if (a.id != EmailIds.forEmail(a.email) || a.folders.none { it.name.isNotBlank() }) return null
            val step = when {
                AskEvidenceScope.mail(a) != null -> FocusSyncStep.READY
                a.state == EmailState.NEEDS_PASSWORD -> FocusSyncStep.AUTH
                a.state == EmailState.FAILED -> FocusSyncStep.FAILED
                a.state == EmailState.SYNCING && a.lastSyncAt > 0 -> FocusSyncStep.RUNNING
                else -> FocusSyncStep.UNAVAILABLE
            }
            val identity = listOf(a.id, a.addedAt.toString(), a.provider, a.host, a.port.toString()) + a.folders.map { it.name }.sorted()
            return FocusConnectorSource(a.id, key(identity), a.lastSyncAt, step)
        }

        fun current(context: Context, id: String) = if (EmailIds.isSafe(id)) EmailAccounts.get(context, id)?.let(::mail)
            else WebSources.get(context, id)?.let(::web)
    }
}

/** Explicit refresh only. Cancellation stops these observers, not a shared manual sync or the user's schedules. */
suspend fun ConnectorScheduler.refreshFocusSources(context: Context, onStatus: (String) -> Unit): Boolean {
    val app = context.applicationContext
    return reportFocusSources(onStatus, LumoLog::focusFailure) {
        withContext(Dispatchers.IO) {
            if (!FocusRuntime.unlocked(app)) emptyList() else
                (WebSources.all(app).mapNotNull(FocusConnectorSource::web) + EmailAccounts.all(app).mapNotNull(FocusConnectorSource::mail))
                    .map { source -> watchFocusSource(app, source).flowOn(Dispatchers.IO) }
        }
    }
}

private fun ConnectorScheduler.watchFocusSource(app: Context, source: FocusConnectorSource) = flow {
    // An already-running source may be observed, never used to authorize another request.
    if (source.step != FocusSyncStep.READY && source.step != FocusSyncStep.RUNNING) { emit(source.step); return@flow }
    val work = WorkManager.getInstance(app)
    val name = manualName(source.id)
    val byName = work.getWorkInfosForUniqueWorkFlow(name)
    val before = byName.first()
    val active = before.singleOrNull { !it.state.isFinished }
    fun current() = if (FocusRuntime.unlocked(app)) FocusConnectorSource.current(app, source.id) else null
    val now = if (active == null) current() else null
    if (active == null && (source.step == FocusSyncStep.RUNNING || now?.step == FocusSyncStep.RUNNING)) {
        // A periodic or sign-in worker already owns this read. Observe its completion without issuing a manual sync.
        work.getWorkInfosByTagFlow(ConnectorSyncWorker::class.java.name).first { jobs ->
            val now = current()
            val step = if (now?.grant == source.grant && now.step == FocusSyncStep.RUNNING) {
                if (jobs.any { it.state == WorkInfo.State.RUNNING }) FocusSyncStep.RUNNING else FocusSyncStep.UNAVAILABLE
            } else source.finished(now, true)
            emit(step)
            step != FocusSyncStep.RUNNING
        }
        return@flow
    }
    val id = active?.id ?: run {
        if (now?.canRun(source.grant) != true) {
            emit(if (now?.grant == source.grant) now.step else FocusSyncStep.UNAVAILABLE)
            return@flow
        }
        val request = manualRequest(source.id, source.grant)
        work.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request).await()
        // KEEP can discard our UUID. Pin the accepted request or its concurrent winner, never old terminal history.
        acceptedFocusWork(request.id, before.map { it.id }, byName.first().map { it.id }) ?: run {
            emit(FocusSyncStep.UNAVAILABLE); return@flow
        }
    }
    val updates = work.getWorkInfoByIdFlow(id).map { info ->
        when (info?.state) {
            WorkInfo.State.BLOCKED, WorkInfo.State.ENQUEUED -> if (info.runAttemptCount > 0) source.retry(current()) else FocusSyncStep.QUEUED
            WorkInfo.State.RUNNING -> FocusSyncStep.RUNNING
            WorkInfo.State.SUCCEEDED, WorkInfo.State.FAILED -> source.finished(current(), info.state == WorkInfo.State.SUCCEEDED)
            else -> FocusSyncStep.UNAVAILABLE
        }
    }
    watchFocusSteps(updates) { emit(it) }
}

internal fun acceptedFocusWork(request: UUID, before: List<UUID>, after: List<UUID>): UUID? =
    if (request in after) request else (after - before.toSet()).singleOrNull()

/** Offline/blocked jobs stay with WorkManager. Don't hold the caller waiting for a network or a backoff. */
internal suspend fun watchFocusSteps(updates: Flow<FocusSyncStep>, report: suspend (FocusSyncStep) -> Unit) {
    val started = withTimeoutOrNull(8_000L) { updates.first { report(it); it != FocusSyncStep.QUEUED } }
    if (started == FocusSyncStep.RUNNING) updates.first { report(it); it != FocusSyncStep.RUNNING }
}

/** Serialize progress callbacks in the caller's context. Keep completed results if another source is still pending. */
internal suspend fun reportFocusSources(onStatus: (String) -> Unit, onFailure: (FocusFailureReason) -> Unit = {},
    sources: suspend () -> List<Flow<FocusSyncStep>>): Boolean {
    var latest = emptyList<FocusSyncStep>()
    var readFailed = false
    fun summary(final: Boolean = false) = if (readFailed) "Could not check connected sources" else if (latest.isEmpty()) "No connected sources available" else "Connected sources: " +
        latest.groupingBy { it }.eachCount().entries.joinToString(" · ") { (step, n) ->
            val label = if (!final) step.label else when (step) {
                FocusSyncStep.QUEUED, FocusSyncStep.RUNNING -> "still ${step.label}"
                FocusSyncStep.READY -> "not confirmed"
                else -> step.label
            }
            "$n $label"
        }
    onStatus("Checking connected sources")
    val completed = withTimeoutOrNull(90_000L) {
        val available = try { sources() } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { readFailed = true; onFailure(FocusFailureReason.SOURCE_READ); emptyList() }
        val flows = available.map { source -> source.onStart { emit(FocusSyncStep.READY) }.catch {
            if (it is CancellationException) throw it
            emit(FocusSyncStep.UNAVAILABLE)
        } }
        if (flows.isNotEmpty()) combine(flows) { it.toList() }.distinctUntilChanged().collect {
            latest = it
            onStatus(summary())
        }
        true
    }
    // Report each observed terminal reason once per refresh. Queued/retrying/stale are not failures.
    latest.mapNotNull { when (it) {
        FocusSyncStep.AUTH -> FocusFailureReason.SIGN_IN
        FocusSyncStep.FAILED -> FocusFailureReason.SOURCE_READ
        FocusSyncStep.UNAVAILABLE -> FocusFailureReason.SOURCE_UNAVAILABLE
        else -> null
    } }.distinct().forEach(onFailure)
    if (completed == null) onFailure(FocusFailureReason.TIMEOUT)
    onStatus(summary(final = true))
    return FocusSyncStep.FRESH in latest
}
