package com.sudhansh6.lumo

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Only fixed labels enter this history. Never pass it a model, package, source, prompt or provider detail. */
internal enum class FocusFailureReason(val label: String) {
    TIMEOUT("Refresh timed out."), SOURCE_UNAVAILABLE("A connected source was unavailable."),
    SOURCE_READ("Could not read a connected source."), SIGN_IN("A connected source needs sign-in."),
    MODEL_RESPONSE("The model response could not be used."), REFRESH("Could not finish refreshing Focus."),
    SAVE("Could not save the refresh result.")
}

internal data class DiagnosticEntry(val at: Long, val component: String, val reason: String)
internal data class DiagnosticView(val rows: List<DiagnosticEntry>, val durable: Boolean)

internal data class DiagnosticIssue(val component: String, val reason: String)
internal data class DiagnosticIssueCount(val issue: DiagnosticIssue, val count: Int, val lastAt: Long)

internal fun summarizeIssues(rows: List<DiagnosticEntry>): List<DiagnosticIssueCount> =
    rows.groupBy { DiagnosticIssue(it.component, it.reason) }.map { (issue, entries) ->
        DiagnosticIssueCount(issue, entries.size, entries.maxOf { it.at })
    }.sortedWith(compareByDescending<DiagnosticIssueCount> { it.count }.thenByDescending { it.lastAt }
        .thenBy { it.issue.component }.thenBy { it.issue.reason })


private enum class CommonFailure(val label: String? = null) {
    DEFAULT, PROVIDER_ACCESS("The provider denied access."), MODEL_NOT_FOUND("The requested model or endpoint was not found."),
    PROVIDER_TIMEOUT("The provider request timed out."), RATE_LIMIT("The provider's request limit was reached."),
    PROVIDER_UNAVAILABLE("The provider was unavailable."), PROVIDER_REJECTED("The provider rejected the request."),
    OPERATION_TIMEOUT("The operation timed out."), UNREACHABLE("The service could not be reached."), ACCESS("Access was denied.")
}

/** Constructible only from known enums. Wire names are stable across enum reordering; labels never go to disk. */
internal class DiagnosticRecord private constructor(val at: Long, private val event: LogEvent, private val detail: Enum<*>) {
    fun encode() = "$at\t${event.name}\t${detail.name}"
    fun row() = DiagnosticEntry(at, requireNotNull(event.component), when (detail) {
        is FocusFailureReason -> detail.label
        is LiveFailure -> if (event == LogEvent.OPENAI_LIVE_FAILED) detail.liveMessage(AiProviderKind.OPENAI) else detail.message
        is CommonFailure -> detail.label
        else -> null
    } ?: requireNotNull(event.problem))

    companion object {
        fun capture(at: Long, event: LogEvent, code: Int?, state: Enum<*>?, failure: Throwable?): DiagnosticRecord? {
            if (event.component == null || event.problem == null || failure is CancellationException) return null
            val detail = when {
                event == LogEvent.FOCUS_REFRESH_FAILED && state is FocusFailureReason -> state
                (event == LogEvent.LIVE_SERVER_ERROR || event == LogEvent.OPENAI_LIVE_FAILED) && state is LiveFailure -> state
                event == LogEvent.GEMINI_REQUEST_FAILED || event == LogEvent.CLOUD_REQUEST_FAILED -> when (code) {
                    401, 403 -> CommonFailure.PROVIDER_ACCESS
                    404 -> CommonFailure.MODEL_NOT_FOUND
                    408, 504 -> CommonFailure.PROVIDER_TIMEOUT
                    429 -> CommonFailure.RATE_LIMIT
                    in 500..599 -> CommonFailure.PROVIDER_UNAVAILABLE
                    in 400..499 -> CommonFailure.PROVIDER_REJECTED
                    else -> null
                }
                else -> null
            } ?: when (failure) {
                is SocketTimeoutException -> CommonFailure.OPERATION_TIMEOUT
                is UnknownHostException -> CommonFailure.UNREACHABLE
                is SecurityException -> CommonFailure.ACCESS
                else -> CommonFailure.DEFAULT
            }
            return DiagnosticRecord(at, event, detail)
        }

        fun decode(line: String): DiagnosticRecord? {
            val fields = line.split('\t', limit = 3)
            if (fields.size != 3) return null
            val at = fields[0].toLongOrNull()?.takeIf { it >= 0 } ?: return null
            val event = LogEvent.entries.find { it.name == fields[1] && it.component != null && it.problem != null } ?: return null
            val key = fields[2]
            val detail = when (event) {
                LogEvent.FOCUS_REFRESH_FAILED -> FocusFailureReason.entries.find { it.name == key }
                LogEvent.LIVE_SERVER_ERROR, LogEvent.OPENAI_LIVE_FAILED -> LiveFailure.entries.find { it.name == key }
                else -> null
            } ?: CommonFailure.entries.find { it.name == key } ?: return null
            return DiagnosticRecord(at, event, detail)
        }
    }
}

internal class DiagnosticHistory(private val io: CoroutineDispatcher = Dispatchers.IO, private val clock: () -> Long = System::currentTimeMillis) {
    private val pending = ArrayDeque<DiagnosticRecord>() // Newest first, bounded even if storage is unavailable.
    private val revision = MutableStateFlow(0L)
    private val writes = Channel<Unit>(Channel.CONFLATED)
    private val transaction = Mutex()
    private val diskChanges = MutableStateFlow<Flow<Unit>>(emptyFlow())
    @Volatile private var journal: DiagnosticJournal? = null

    @Synchronized fun attach(directory: File, scope: CoroutineScope = CoroutineScope(SupervisorJob() + io),
        watch: (File) -> Flow<Unit> = ::watchDiagnosticFile) {
        if (journal != null) return
        val file = File(directory, "lumo-errors-v1.tsv")
        journal = DiagnosticJournal(file)
        diskChanges.value = watch(file)
        scope.launch(io) {
            for (signal in writes) {
                var retryMs = 1_000L
                while (true) {
                    val result = snapshot()
                    if (result.durable || result.rows.isEmpty()) break
                    // Storage may be temporarily unavailable (e.g. before unlock). Don't need a Settings visit to retry.
                    delay(retryMs)
                    retryMs = (retryMs * 2).coerceAtMost(RECHECK_MS)
                }
            }
        }
        writes.trySend(Unit) // Prune old records on launch, including after a long absence.
        revision.value++
    }

    fun record(event: LogEvent, code: Int? = null, state: Enum<*>? = null, failure: Throwable? = null) {
        if (event.component == null) return
        val row = DiagnosticRecord.capture(clock(), event, code, state, failure) ?: return
        synchronized(this) {
            if (pending.size == LIMIT) pending.removeLast()
            pending.addFirst(row)
            revision.value++
            writes.trySend(Unit)
        }
    }

    private suspend fun snapshot(): DiagnosticView {
        val store = journal ?: return synchronized(this) { DiagnosticView(visible(pending, clock()).map { it.row() }, false) }
        return withContext(io) {
            transaction.withLock {
                val batch = synchronized(this@DiagnosticHistory) { pending.toList() }
                try {
                    val saved = store.exchange(batch, clock)
                    // A new event may be identical to an older one. Acknowledge only the exact instances committed.
                    synchronized(this@DiagnosticHistory) { pending.removeAll(batch.toSet()) }
                    DiagnosticView(saved.map { it.row() }, true)
                } catch (_: IOException) {
                    DiagnosticView(visible(batch, clock()).map { it.row() }, false)
                } catch (_: SecurityException) {
                    DiagnosticView(visible(batch, clock()).map { it.row() }, false)
                }
            }
        }
    }

    /** While visible, both in-process events and other writers' atomic replacements wake the view. A slow
     * reconciliation also covers dropped filesystem notifications and wall-clock changes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val view: Flow<DiagnosticView> = diskChanges.flatMapLatest { external -> merge(revision.map {}, external) }
        .conflate().transformLatest {
            while (true) {
                val snapshot = snapshot()
                emit(snapshot)
                val expiry = snapshot.rows.lastOrNull()?.at?.plus(HOUR_MS)?.minus(clock())
                val next = if (journal == null) expiry ?: break else minOf(RECHECK_MS, expiry ?: RECHECK_MS)
                delay(next.coerceAtLeast(1L))
            }
        }.distinctUntilChanged()
    val lastHour = view.map { it.rows }.distinctUntilChanged()

    companion object {
        const val LIMIT = 128
        const val HOUR_MS = 3_600_000L
        const val RECHECK_MS = 60_000L
        fun visible(rows: Iterable<DiagnosticRecord>, now: Long) = rows.filter { it.at > now - HOUR_MS && it.at <= now }
            .sortedByDescending { it.at }.take(LIMIT)
    }
}
