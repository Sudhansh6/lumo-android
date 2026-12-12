package com.sudhansh6.lumo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

/**
 * Schedules the generic Web connector. Two 15-minute periodic checks, both with battery not low: one on unmetered
 * (Wi‑Fi) network for every due source, one on any network for sources whose site profile says network "any"
 * (people messages) and Email accounts (every 15 minutes). A source is due after its profile's refreshMinutes (default 120). Or on demand.
 */
object ConnectorScheduler {
    private const val PERIODIC_NAME = "lumo-web-context-periodic"
    private const val PERIODIC_ANY_NAME = "lumo-web-context-any-network"
    private const val WAKE_NAME = "lumo-web-context-wake"
    private const val MAIL_EVENT_NAME = "lumo-email-event"
    private const val MANUAL_PREFIX = "lumo-web-context-manual-"

    @Volatile private var scheduled = false

    /** Once per process (screen-on calls this often). */
    fun ensureScheduled(context: Context) {
        if (scheduled) return
        scheduled = true
        val app = context.applicationContext
        fun periodic(network: NetworkType, scope: String) = PeriodicWorkRequestBuilder<ConnectorSyncWorker>(15, TimeUnit.MINUTES)
            .setInputData(Data.Builder().putString(ConnectorSyncWorker.KEY_SCOPE, scope).build())
            .setConstraints(Constraints.Builder().setRequiredNetworkType(network).setRequiresBatteryNotLow(true).build())
            .build()
        val work = WorkManager.getInstance(app)
        // UPDATE replaces the old 30-minute schedule of the per-app connectors.
        work.enqueueUniquePeriodicWork(PERIODIC_NAME, ExistingPeriodicWorkPolicy.UPDATE, periodic(NetworkType.UNMETERED, WebSchedule.UNMETERED))
        work.enqueueUniquePeriodicWork(PERIODIC_ANY_NAME, ExistingPeriodicWorkPolicy.UPDATE, periodic(NetworkType.CONNECTED, WebSchedule.ANY))
        Thread { runCatching { WebSources.migrateOnce(app) } }.start()
    }

    /** Same sync lane, but never cancel an active read when Agent reconciles or restarts. */
    internal fun syncAuthoredReader(context: Context, sourceId: String) {
        if (!WebSourceIds.isSafe(sourceId)) return
        syncNow(context, sourceId)
    }

    /** A user-requested sync of one Web source or Email account: any network. */
    fun syncNow(context: Context, sourceId: String) {
        if (!WebSourceIds.isSafe(sourceId) && !EmailIds.isSafe(sourceId)) return
        val app = context.applicationContext
        if (!WebSourceIds.isSafe(sourceId)) {
            WorkManager.getInstance(app).enqueueUniqueWork(manualName(sourceId), ExistingWorkPolicy.REPLACE, manualRequest(sourceId))
            return
        }
        val source = WebSources.get(app, sourceId) ?: return
        websiteWork(app, source)
    }

    private fun websiteWork(
        app: Context, source: WebSource, routine: Boolean = false,
        network: NetworkType = NetworkType.CONNECTED, afterSignIn: Boolean = false,
    ): androidx.work.Operation? {
        if (app.phoneLocked() || !WebSourceIds.isSafe(source.id) || source.id != WebSourceIds.forUrl(source.url)) return null
        val current = WebSources.get(app, source.id) ?: return null
        if (current.addedAt != source.addedAt || current.url != source.url || !WebUrls.permitsCapture(current.url)) return null
        val input = Data.Builder().putString(ConnectorSyncWorker.KEY_ONLY_ID, source.id)
            .putLong(MindSourceJobs.CREATED, System.currentTimeMillis()).putLong(MindSourceJobs.ADDED, source.addedAt)
            .putBoolean(MindSourceJobs.ROUTINE, routine).build()
        val policy = if (afterSignIn) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP
        return WorkManager.getInstance(app).enqueueUniqueWork(manualName(source.id), policy, request(input, network))
    }

    internal suspend fun requestWebsiteRefresh(
        context: Context, source: WebSource, routine: Boolean = false, network: NetworkType = NetworkType.CONNECTED,
    ): Boolean {
        return try {
            val operation = websiteWork(context.applicationContext, source, routine, network) ?: return false
            operation.await()
            !context.phoneLocked()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            LumoLog.record(LogEvent.WEB_SYNC_FAILED, failure = error)
            false
        }
    }

    internal fun manualName(id: String) = MANUAL_PREFIX + id
    internal fun manualRequest(id: String, focusGrant: String? = null) = request(Data.Builder()
        .putString(ConnectorSyncWorker.KEY_ONLY_ID, id).putString(ConnectorSyncWorker.KEY_FOCUS_GRANT, focusGrant).build())

    /** The completed sign-in needs a fresh read, even when an earlier sync was interrupted by the login screen. */
    fun syncAfterSignIn(context: Context, sourceId: String) {
        if (!WebSourceIds.isSafe(sourceId)) return
        val app = context.applicationContext
        val source = WebSources.get(app, sourceId) ?: return
        websiteWork(app, source, afterSignIn = true)
    }

    /**
     * A mail app posted an email notification: sync Email accounts soon (any network), at most every 2 minutes.
     * The notification only carries a preview; IMAP gives the full body and attachments.
     */
    fun onMailEvent(context: Context) {
        enqueue(context, MAIL_EVENT_NAME, Data.Builder().putString(ConnectorSyncWorker.KEY_SCOPE, WebSchedule.MAIL_EVENT).build())
    }

    /** Screen-on/unlock: due sources only (never more often than their schedule), respecting each network policy. */
    fun syncIfDue(context: Context) {
        enqueue(context, WAKE_NAME, Data.Builder().putString(ConnectorSyncWorker.KEY_SCOPE, WebSchedule.WAKE).build())
    }

    private fun request(input: Data, network: NetworkType = NetworkType.CONNECTED) = OneTimeWorkRequestBuilder<ConnectorSyncWorker>()
        .setInputData(input)
        .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
        .build()

    private fun enqueue(context: Context, name: String, input: Data, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(name, policy, request(input))
    }
}

/** Whether the default network (never a pinned Wi-Fi Network) can carry a web read. Used by the worker and :connector_web. */
internal object WebNetwork {
    // AOSP Android 10+ capability 24 is @SystemApi (absent from public SDK stubs).
    // Query through the public hasCapability API, without reflection or hidden API calls.
    private const val PARTIAL_CONNECTIVITY = 24

    data class State(val internet: Boolean, val validated: Boolean, val captive: Boolean, val partial: Boolean) {
        // Android can report VALIDATED and PARTIAL_CONNECTIVITY together on an accepted airport network.
        val ready: Boolean get() = internet && validated && !captive && !partial
    }

    private fun state(caps: NetworkCapabilities?) = State(
        caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true,
        caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
        caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true,
        caps?.hasCapability(PARTIAL_CONNECTIVITY) == true,
    )

    fun read(context: Context): State {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return state(null)
        return state(manager.activeNetwork?.let(manager::getNetworkCapabilities))
    }

    /** SSL, authentication and page errors remain errors even if connectivity is degraded. */
    fun failureState(code: Int, ready: Boolean): WebSourceState = if (!ready && code in setOf(
            android.webkit.WebViewClient.ERROR_HOST_LOOKUP, android.webkit.WebViewClient.ERROR_CONNECT,
            android.webkit.WebViewClient.ERROR_IO, android.webkit.WebViewClient.ERROR_TIMEOUT,
            android.webkit.WebViewClient.ERROR_UNKNOWN,
        )) WebSourceState.WAITING_FOR_NETWORK else WebSourceState.FAILED
}

/** One writer per website. Authenticated/legacy reads also share one WebView, while isolated
 * public snapshots need neither that WebView nor its lock. */
internal class WebSyncLane {
    private val legacy = Mutex()
    private data class Scope(val lock: Mutex = Mutex(), var requests: Int = 0)
    private val active = mutableMapOf<String, Scope>()

    suspend fun <T> run(block: suspend () -> T): T = legacy.withLock { block() }

    suspend fun <T> scoped(id: String, isolatedPublic: () -> Boolean, block: suspend (Boolean) -> T): T {
        val scope = synchronized(active) { active.getOrPut(id, ::Scope).also { it.requests++ } }
        return try {
            scope.lock.withLock { if (isolatedPublic()) block(true) else run { block(false) } }
        } finally {
            synchronized(active) { if (--scope.requests == 0) active.remove(id) }
        }
    }

    companion object { val shared = WebSyncLane() }
}

class ConnectorSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        val onlyId = inputData.getString(KEY_ONLY_ID)
        val focusGrant = inputData.getString(KEY_FOCUS_GRANT)
        val requestedAt = inputData.getLong(MindSourceJobs.CREATED, 0L)
        if (requestedAt != 0L) {
            if (!WebSourceIds.isSafe(onlyId) || onlyId == null || focusGrant != null) return@withContext Result.failure()
            val job = MindSourceJobs.Job(id, requestedAt, inputData.getLong(MindSourceJobs.ADDED, 0L),
                routine = inputData.getBoolean(MindSourceJobs.ROUTINE, false))
            return@withContext WebSyncLane.shared.scoped(onlyId, { publicReader(context, onlyId) }) { isolated ->
                syncMindJob(context, onlyId, job, isolated)
            }
        }
        fun allowed() = focusGrant == null || (onlyId != null && FocusRuntime.unlocked(context) &&
            FocusConnectorSource.current(context, onlyId)?.canRun(focusGrant, retry = runAttemptCount > 0) == true)
        if (!allowed()) return@withContext Result.failure()
        if (focusGrant == null) WebSources.migrateOnce(context)
        val now0 = System.currentTimeMillis()
        // Email accounts (IMAP): every due account, or the one asked for. Any network (short, text-only reads).
        val scope = inputData.getString(KEY_SCOPE)
        if (onlyId == null || EmailIds.isSafe(onlyId)) {
            // EmailSync.run normally imports legacy credentials on first use. Focus must never initiate that migration.
            if (focusGrant != null && !context.getSharedPreferences("email_accounts", Context.MODE_PRIVATE)
                    .getBoolean("migrated_gmail_v1", false)) return@withContext Result.failure()
            val ok = EmailSync.run(context, onlyId, now0, if (scope == WebSchedule.MAIL_EVENT) EmailRules.EVENT_INTERVAL_MS else EmailRules.INTERVAL_MS)
            if (onlyId != null) return@withContext if (ok) Result.success() else Result.retry()
            if (scope == WebSchedule.MAIL_EVENT) return@withContext Result.success()
        }
        if (onlyId == null) return@withContext scheduleWeb(context, scope)
        WebSyncLane.shared.scoped(onlyId, { publicReader(context, onlyId) }) { isolated ->
            if (allowed()) syncWeb(context, onlyId, isolatedPublic = isolated) else Result.failure()
        }
    }

    private fun publicReader(context: Context, id: String): Boolean {
        val source = WebSources.get(context, id) ?: return false
        val reader = UiConfigStore.shared(context.filesDir).state.value.config.authoredConnectors[id]
        return source.addedAt > 0 && reader?.publicLinkedAt == source.addedAt
    }

    private suspend fun scheduleWeb(context: Context, scope: String?): Result {
        if (context.phoneLocked()) return Result.retry()
        val profiles = WebSites.all(context)
        val metered = context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: true
        val now = System.currentTimeMillis()
        val mode = scope ?: WebSchedule.UNMETERED
        val targets = WebSchedule.pick(WebSources.all(context).filter { WebUrls.permitsCapture(it.url) },
            { WebSites.match(profiles, it.url) }, mode, metered, now).take(MAX_PER_RUN)
        var submitted = true
        for (source in targets) {
            val profile = WebSites.match(profiles, source.url)
            if (!ConnectorScheduler.requestWebsiteRefresh(context, source, routine = true,
                network = MindPolicy.websiteWorkNetwork(mode, profile))) submitted = false
        }
        return if (submitted) Result.success() else Result.retry()
    }

    private suspend fun syncMindJob(context: Context, onlyId: String, job: MindSourceJobs.Job, isolatedPublic: Boolean): Result {
        val now = System.currentTimeMillis()
        if (!MindSourceJobs.valid(job, now)) return Result.success()
        if (context.phoneLocked()) return Result.retry()
        val phase = MindDeviceRuntime.localJobStep(context, job.frame(MindCompanionWire.Kind.SOURCE_BEGIN, now))
            ?: return Result.retry()
        if (phase != MindCompanionWire.Outcome.RUN_LOCAL) {
            val completed = MindSourceJobs.Phase.entries.firstOrNull { it.receipt == phase } ?: return Result.failure()
            return if (MindSourceJobs.publish(context, job, completed)) Result.success() else Result.retry()
        }
        if (!MindSourceJobs.publish(context, job, MindSourceJobs.Phase.RUNNING)) return Result.retry()
        var current = WebSources.get(context, onlyId)
        val terminal = when {
            !MindSourceJobs.matches(job, current) -> MindSourceJobs.Phase.SKIPPED
            else -> MindSourceJobs.saved(current, job) ?: run {
                if (context.phoneLocked()) return Result.retry()
                syncWeb(context, onlyId, job, isolatedPublic)
                if (context.phoneLocked()) return Result.retry()
                current = WebSources.get(context, onlyId)
                if (!MindSourceJobs.matches(job, current)) MindSourceJobs.Phase.SKIPPED
                else MindSourceJobs.saved(current, job) ?: return Result.retry()
            }
        }
        val completion = terminal.completion ?: return Result.failure()
        val committed = MindDeviceRuntime.localJobStep(context, job.frame(completion, System.currentTimeMillis()))
        return if (committed == terminal.receipt && MindSourceJobs.publish(context, job, terminal)) Result.success()
            else Result.retry()
    }

    private suspend fun syncWeb(context: Context, id: String, job: MindSourceJobs.Job? = null,
                                isolatedPublic: Boolean = false): Result {
        val target = WebSources.get(context, id)?.takeIf {
            WebUrls.permitsCapture(it.url) && (job == null || MindSourceJobs.matches(job, it))
        } ?: return Result.success()
        val profiles = WebSites.all(context)
        val readerConfig = UiConfigStore.shared(context.filesDir).load().config
        // A reader changed while waiting. Re-enter with the real lane rather than using
        // a signed-in/shared WebView without the legacy lock or routing a stale generation.
        val configuredPublic = readerConfig.authoredConnectors[id]?.publicLinkedAt?.let { it > 0 } == true
        if (isolatedPublic && !configuredPublic) return Result.retry()
        val targets = listOf(target)
        val messageReaders = targets.associate { it.id to MessageReaders.forSource(readerConfig, it.id, it.url) }
        val readers = readerConfig.authoredConnectors.filterKeys { id ->
            targets.any { it.id == id && AuthoredConnectors.eligible(it.url, WebSites.match(profiles, it.url)) }
        }
        val started = System.currentTimeMillis()
        // Android 12+ lets a background app start the :connector_web foreground service only while it is itself in a
        // foreground-service state; the worker's own notification (separate id) provides that.
        // WorkManager's network constraint passes captive and partial networks; mark them and let WorkManager retry.
        if (!WebNetwork.read(context).ready) {
            targets.forEach { target -> WebSources.update(context, target.id) {
                it.copy(state = WebSourceState.WAITING_FOR_NETWORK, error = WebFailure.WAITING_FOR_INTERNET)
            } }
            LumoBus.publish(WEB_SOURCES_EVENT, "count" to targets.size.toString())
            return Result.retry()
        }
        if (!configuredPublic) runCatching { setForeground(foregroundInfo()) }
        val before = targets.associate { it.id to ContextStore.webItems(context, it.id) }
        // lastTriedAt now: a run that dies (a renderer crash) still waits a full interval before the next try.
        targets.forEach { target -> WebSources.update(context, target.id) { it.copy(state = WebSourceState.SYNCING, lastTriedAt = started) } }
        LumoBus.publish(WEB_SOURCES_EVENT, "count" to targets.size.toString())
        val timeout = targets.sumOf { target ->
            WebSites.match(profiles, target.url).let { WEB_PAGE_TIMEOUT_MS + it.keepAliveSeconds * 1000L + it.extract.followMax * ConnectorWebRunner.FOLLOW_TIMEOUT_MS }
        } + 30_000L
        // Public authored maps never run in the signed-in, shared legacy WebView.
        val (publicTargets, legacyTargets) = targets.partition {
            readerConfig.authoredConnectors[it.id]?.publicLinkedAt?.let { generation -> generation > 0 } == true
        }
        val publicOutcomes = publicTargets.associate { target ->
            val reader = readerConfig.authoredConnectors.getValue(target.id)
            val read = ReaderBrowser.refresh(context, target, reader, canPrepareRepair = job != null)
            val saved = read.records?.let { WebSources.acceptPublicReader(context, target, reader, it) } == true
            target.id to if (saved) Outcome(WebSourceState.SYNCED, "")
                else Outcome(WebSourceState.FAILED, "", if (read.repair == null) AuthoredConnectors.NO_MATCH
                    else "Reader changed. A replacement is ready to review in Agent.", repair = read.repair)
        }
        var (outcomes, problem) = if (legacyTargets.isEmpty()) emptyMap<String, Outcome>() to RunProblem()
            else runWebService(legacyTargets, timeout, readers, messageReaders)
        outcomes = outcomes + publicOutcomes
        if (problem.crashed) {
            // The reader process died (a Chromium crash): one retry of the unfinished sites after a pause.
            delay(ReaderCrash.BACKOFF_MS)
            val rest = legacyTargets.filter { outcomes[it.id] == null }
            val (more, again) = runWebService(rest, timeout, readers, messageReaders)
            outcomes = outcomes + more
            problem = again
        }
        val now = System.currentTimeMillis()
        var failures = 0
        var waiting = false
        var fresh = 0
        var messages = false
        targets.forEach { target ->
            val after = ContextStore.webItems(context, target.id)
            if (job != null && context.phoneLocked()) return@forEach
            val current = WebSources.get(context, target.id)
            if (current != null && (job != null && !MindSourceJobs.matches(job, current) ||
                publicOutcomes.containsKey(target.id) && current.addedAt != target.addedAt)) return@forEach
            if (current == null) {
                // Removed while syncing: the page may have been written after the purge.
                after.forEach { SearchIndex.delete(context, WebSourceIndex.id(it)) }
                WebSources.items(context).delete(target.id)
                return@forEach
            }
            val outcome = outcomes[target.id]
            val liveConfig = UiConfigStore.shared(context.filesDir).state.value.config
            val liveReader = liveConfig.authoredConnectors[target.id]
                ?.takeIf { AuthoredConnectors.eligible(target.url, WebSites.match(profiles, target.url)) }
            if (liveReader != readers[target.id] || MessageReaders.forSource(liveConfig, target.id, target.url) != messageReaders[target.id]) {
                // Do not promote observations from a prior rule or leave the source permanently Syncing.
                WebSources.update(context, target.id) { it.copy(state = target.state, lastTriedAt = target.lastTriedAt) }
                return@forEach
            }
            if (outcome != null && outcome.state == null) {
                // Not started (the user opened the site in Lumo meanwhile): keep its state; due again next check.
                WebSources.update(context, target.id) { it.copy(state = target.state, lastTriedAt = target.lastTriedAt, error = target.error) }
                return@forEach
            }
            val state = outcome?.state ?: WebSourceState.FAILED
            if (state == WebSourceState.WAITING_FOR_NETWORK) waiting = true
            val reason = when {
                state == WebSourceState.SYNCED -> ""
                outcome == null && problem.crashed -> WebFailure.CRASHED
                outcome == null -> WebFailure.noResult(problem.startError, problem.timedOut)
                else -> outcome.reason
            }
            val crashedAt = reason == WebFailure.CRASHED
            if (state == WebSourceState.FAILED || state == WebSourceState.NEEDS_SIGN_IN) failures++
            val diff = WebDiff.apply(before[target.id].orEmpty(), after, now)
            // Upsert every current item (SearchIndex skips unchanged rows), so an interrupted run cannot leave gaps.
            WebSourceIndex.apply(diff.copy(added = after, changed = emptyList()), { hit, ts -> SearchIndex.upsert(context, hit, ts) }, { SearchIndex.delete(context, it) })
            val currentReaderRevision = AuthoredConnectors.revision(liveReader)
            val changed = diff.added.size + diff.changed.size + diff.removed.size
            WebSources.update(context, target.id) {
                if (job != null && !MindSourceJobs.matches(job, it) ||
                    publicOutcomes.containsKey(target.id) && it.addedAt != target.addedAt) return@update it
                val refreshed = it.copy(
                    state = state, title = outcome?.title?.takeIf(String::isNotBlank) ?: it.title, items = after.size, error = reason,
                    readerRevision = if (state == WebSourceState.WAITING_FOR_NETWORK) it.readerRevision else AuthoredConnectors.revision(readers[target.id]),
                    messageReaderRevision = if (state == WebSourceState.SYNCED) MessageReaders.revision(messageReaders[target.id]) else it.messageReaderRevision,
                    repairedReader = if (state == WebSourceState.SYNCED) outcome?.reason == AuthoredConnectors.FALLBACK else it.repairedReader,
                    signInAvailable = when (state) {
                        WebSourceState.SYNCED -> outcome?.signInAvailable == true
                        WebSourceState.NEEDS_SIGN_IN -> false
                        else -> it.signInAvailable
                    },
                    crashedAt = if (crashedAt) now else if (state == WebSourceState.SYNCED) 0L else it.crashedAt,
                    lastTriedAt = if (state == WebSourceState.WAITING_FOR_NETWORK) target.lastTriedAt else now,
                    lastSyncAt = if (state == WebSourceState.SYNCED) now else it.lastSyncAt,
                    publicReaderRepair = if (context.phoneLocked()) null else outcome?.repair,
                    quietPublicRefreshes = WebSourceCadence.next(it.quietPublicRefreshes,
                        routine = job?.routine == true,
                        stablePublicRead = liveReader?.publicLinkedAt == it.addedAt && it.addedAt > 0 &&
                            state == WebSourceState.SYNCED && it.readerRevision == currentReaderRevision && after.isNotEmpty(),
                        changed = changed != 0),
                )
                MindSourceJobs.stamp(refreshed, job, MindSourceJobs.Phase.from(state))
            }
            LumoLog.record(LogEvent.WEB_PAGE, count = after.size, state = state)
            fresh += changed
            if (changed > 0 && WebSites.match(profiles, target.url).messages) messages = true
            // Emit only what is new or changed.
            if (changed > 0) LumoBus.publish("context.web", "connector" to target.id, "path" to "context/web/${target.id}.jsonl", "count" to changed.toString())
        }
        LumoLog.record(LogEvent.WEB_SYNC, count = fresh, code = failures, durationMs = now - started)
        LumoBus.publish(WEB_SOURCES_EVENT, "count" to targets.size.toString())
        // People messages (WhatsApp Web) feed the Inbox (WebMessages); it rebuilds on this event.
        if (messages) LumoBus.publish("notification.feed.changed")
        if (fresh > 0 && job == null) MindWork.enqueue(context, MindWorkContract.Event.SOURCES,
            UiConfigStore.shared(context.filesDir).state.value.revision)
        return if (waiting) Result.retry() else Result.success()
    }

    /** state null: the runner did not start this target. reason: why it didn't sync (plain words). */
    private data class Outcome(val state: WebSourceState?, val title: String, val reason: String = "",
                               val signInAvailable: Boolean = false, val repair: AuthoredReaderRepair? = null)
    /** Why the runner gave no results at all. */
    private data class RunProblem(val startError: String? = null, val timedOut: Boolean = false, val crashed: Boolean = false)

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo()

    private fun foregroundInfo(): ForegroundInfo {
        val notification = ConnectorNotification.notification(applicationContext)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ForegroundInfo(ConnectorNotification.WORKER_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(ConnectorNotification.WORKER_NOTIFICATION_ID, notification)
    }

    private suspend fun runWebService(targets: List<WebSource>, timeout: Long, readers: Map<String, AuthoredConnector>,
        messageReaders: Map<String, MessageReader?>): Pair<Map<String, Outcome>, RunProblem> {
        var startError: String? = null
        var crashed = false
        val outcomes = withTimeoutOrNull(timeout) {
            coroutineScope {
                val done = CompletableDeferred<Map<String, Outcome>>()
                val receiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
                    override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                        if (resultCode == ConnectorWebSyncService.RESULT_STEP) {
                            val id = resultData?.getString(ConnectorWebSyncService.RESULT_STEP_ID)?.takeIf { id -> targets.any { it.id == id } } ?: return
                            resultData.getString(ConnectorWebSyncService.RESULT_STEP_LINE)?.let { SourceActivity.step(id, it) }
                            return
                        }
                        SourceActivity.end(targets.map { it.id })
                        val outcomes = resultData?.getStringArrayList(ConnectorWebSyncService.RESULT_LINES).orEmpty().mapNotNull { line ->
                            val parts = line.split('\t')
                            val name = parts.getOrNull(1) ?: return@mapNotNull null
                            val state = WebSourceState.entries.firstOrNull { it.name == name }
                            if (state == null && name != ConnectorWebSyncService.SKIPPED) return@mapNotNull null
                            parts[0] to Outcome(state, parts.getOrNull(2).orEmpty(), parts.getOrNull(3).orEmpty(),
                                state == WebSourceState.SYNCED && parts.getOrNull(4) == "1")
                        }.toMap()
                        done.complete(outcomes)
                    }
                }
                val intent = Intent(applicationContext, ConnectorWebSyncService::class.java)
                    .putStringArrayListExtra(ConnectorWebSyncService.EXTRA_IDS, ArrayList(targets.map { it.id }))
                    .putStringArrayListExtra(ConnectorWebSyncService.EXTRA_URLS, ArrayList(targets.map { it.url }))
                    .putStringArrayListExtra(ConnectorWebSyncService.EXTRA_READERS, ArrayList(targets.map { AuthoredConnectors.encode(readers[it.id]) }))
                    .putStringArrayListExtra(ConnectorWebSyncService.EXTRA_MESSAGE_READERS, ArrayList(targets.map { MessageReaders.encode(messageReaders[it.id]) }))
                    .putExtra(ConnectorWebSyncService.EXTRA_RECEIVER, receiver)
                try {
                    SourceActivity.start(targets.map { it.id })
                    ContextCompat.startForegroundService(applicationContext, intent)
                } catch (error: Exception) {
                    LumoLog.record(LogEvent.WEB_SYNC_FAILED, failure = error)
                    startError = error.javaClass.simpleName
                    done.complete(emptyMap())
                }
                // A native Chromium crash kills :connector_web without a result: notice it instead of waiting out the timeout.
                val watch = launch {
                    var seen = false
                    while (isActive && !done.isCompleted) {
                        delay(READER_WATCH_MS)
                        val alive = readerAlive()
                        if (alive) seen = true
                        else if (seen) { crashed = true; done.complete(emptyMap()) }
                    }
                }
                try {
                    done.await()
                } catch (cancelled: CancellationException) {
                    runCatching { applicationContext.stopService(Intent(applicationContext, ConnectorWebSyncService::class.java)) }
                    throw cancelled
                } finally {
                    watch.cancel()
                }
            }
        }
        // Timed out, crashed or cancelled-by-timeout: the live view must not keep saying it is reading.
        SourceActivity.end(targets.map { it.id })
        if (outcomes == null) { LumoLog.record(LogEvent.WEB_SYNC_FAILED, durationMs = timeout); targets.forEach { SourceActivity.step(it.id, "Stopped: took too long") } }
        if (crashed) targets.forEach { SourceActivity.step(it.id, "Stopped: the page reader closed") }
        if (crashed) LumoLog.record(LogEvent.WEB_SYNC_FAILED, code = -1)
        return (outcomes ?: emptyMap()) to RunProblem(startError, timedOut = outcomes == null, crashed = crashed)
    }

    private fun readerAlive(): Boolean {
        val name = applicationContext.packageName + ":connector_web"
        return applicationContext.getSystemService(android.app.ActivityManager::class.java)?.runningAppProcesses?.any { it.processName == name } == true
    }

    companion object {
        internal const val KEY_FOCUS_GRANT = "connector.focus_grant"
        const val KEY_ONLY_ID = "connector.only_id"
        const val KEY_SCOPE = "connector.scope"
        private const val MAX_PER_RUN = 5
        const val WEB_PAGE_TIMEOUT_MS = 80_000L
        private const val READER_WATCH_MS = 1_000L
    }
}

object ConnectorNotification {
    const val CHANNEL_ID = "lumo_web_context"
    /** The :connector_web service's notification. */
    const val NOTIFICATION_ID = 7318
    /** The worker's own (main process), so the two processes never clobber one notification. */
    const val WORKER_NOTIFICATION_ID = 7317

    fun notification(context: Context): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Website sync", NotificationManager.IMPORTANCE_LOW))
        }
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
            .setContentTitle("Lumo is reading your websites")
            .setContentText("Sources you added in Settings")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }
}
