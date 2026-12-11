package com.sudhansh6.lumo

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.coroutines.CoroutineContext

/** Attribution, not scheduling priority. The caller that knows the trigger can propagate it through child work. */
internal enum class UsageOrigin(val label: String) : CoroutineContext.Element {
    USER("Requested by you"), HOME("Home refresh"), PROACTIVE("Proactive"), BACKGROUND("Background"), UNKNOWN("Unknown trigger");
    override val key get() = Key
    companion object Key : CoroutineContext.Key<UsageOrigin>
}
internal suspend fun usageOrigin(default: UsageOrigin = UsageOrigin.UNKNOWN) = currentCoroutineContext()[UsageOrigin] ?: default
internal enum class UsageFeature(val label: String) {
    ASK("Agent"), HOME("Home"), FOCUS_PROFILE("Focus profile"), FOCUS_RANK("Focus ranking"), RULES("Launcher rules"),
    INTERFACE("Interface"), RECIPES("Web recipes"), DECISIONS("Decisions"), EMBEDDING("Cloud embedding"), DIAGNOSTIC("Connection check"), VOICE("Live voice"), UNKNOWN("Other")
}
@Serializable internal data class UsageTag(val feature: UsageFeature = UsageFeature.UNKNOWN, val origin: UsageOrigin = UsageOrigin.UNKNOWN)
internal enum class CallOutcome(val label: String) { RUNNING("Running"), OK("Completed"), ERROR("Failed"), STOPPED("Stopped"), INTERRUPTED("Interrupted") }
internal enum class UsageProvider(val label: String) { GEMINI("Gemini"), OPENAI("OpenAI"), JEV("System One"), OPENROUTER("OpenRouter") }
internal fun AiProviderKind.analyticsProvider() = when (this) { AiProviderKind.GEMINI -> UsageProvider.GEMINI; AiProviderKind.OPENAI -> UsageProvider.OPENAI; AiProviderKind.OPENROUTER -> UsageProvider.OPENROUTER }

/** No free-form operation, endpoint, error, payload or provider response ID. Both times are local measurements. */
@Serializable internal data class ModelCall(val id: Long, val at: Long, val provider: UsageProvider, val model: String,
    val tag: UsageTag, val outcome: CallOutcome = CallOutcome.RUNNING, val ms: Long? = null, val usage: AiUsage = AiUsage())

internal data class AnalyticsView(val calls: List<ModelCall> = emptyList(), val loaded: Boolean = false, val storageIssue: Boolean = false)

internal class CallBook(private val wall: () -> Long = System::currentTimeMillis, private val nanos: () -> Long = System::nanoTime) {
    private val mutable = MutableStateFlow(AnalyticsView())
    val state = mutable.asStateFlow()
    private var serial = 0L
    private val starts = mutableMapOf<Long, Long>()

    /** All live handles belong to this process. Recovered starts never resume or get invented end times. */
    @Synchronized fun restore(disk: List<ModelCall>, issue: Boolean = false) {
        if (mutable.value.loaded) return
        // IDs are process-local; negative IDs identify the (already closed) restored receipts.
        val recovered = disk.take(LIMIT).mapIndexed { i, row -> row.copy(id = -1L - i, model = safeModel(row.model),
            outcome = if (row.outcome == CallOutcome.RUNNING) CallOutcome.INTERRUPTED else row.outcome) }
        mutable.value = AnalyticsView(keep(mutable.value.calls + recovered), loaded = true, storageIssue = issue)
    }

    @Synchronized fun begin(provider: UsageProvider, model: String, tag: UsageTag): Long {
        val id = ++serial
        starts[id] = nanos()
        val call = ModelCall(id, wall(), provider, safeModel(model), tag)
        mutable.value = mutable.value.copy(calls = listOf(call) + mutable.value.calls)
        return id
    }

    @Synchronized fun end(id: Long, outcome: CallOutcome, usage: AiUsage = AiUsage(), resolvedModel: String? = null) {
        require(outcome != CallOutcome.RUNNING)
        val start = starts.remove(id) ?: return // cancel, EOF and callbacks may race
        val ms = ((nanos() - start) / 1_000_000L).coerceAtLeast(0L)
        mutable.value = mutable.value.copy(calls = keep(mutable.value.calls.map {
            if (it.id != id) it else it.copy(outcome = outcome, ms = ms, usage = usage,
                model = resolvedModel?.let(::safeModel)?.takeUnless { m -> m == UNKNOWN_MODEL } ?: it.model)
        }))
    }

    @Synchronized fun storageIssue(issue: Boolean) { mutable.value = mutable.value.copy(storageIssue = issue) }
    private fun keep(rows: List<ModelCall>): List<ModelCall> {
        var completed = 0
        return rows.filter { it.outcome == CallOutcome.RUNNING || completed++ < LIMIT }
    }
    companion object {
        const val LIMIT = 512
        const val UNKNOWN_MODEL = "Unlisted model"
        // Never retain a URL, user label or opaque credential supplied as a model. Only ordinary known model IDs.
        private val identifier = Regex("(?:(?:openai|meta|google|anthropic|typesafe)/)?(?:gemini|gemma|text-embedding|embedding|gpt|chatgpt|o[1-9]|jev|muse)(?:-[A-Za-z0-9.]{1,18}){0,8}")
        fun safeModel(value: String) = value.removePrefix("models/").takeIf { it.length <= 90 && identifier.matches(it) } ?: UNKNOWN_MODEL
    }
}

/** The application process owns cloud transports and this journal. The web reader and on-device privacy process
 * never attach or write it. IO is serialized and conflated, including across rapid start/end pairs. */
internal object ModelAnalytics {
    val book = CallBook()
    private var attached = false
    @Synchronized fun attach(context: Context) {
        if (attached) return
        attached = true
        val app = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            val journal = ModelJournal(File(app.noBackupFilesDir, "model-attempts-v1.json"))
            val restored = runCatching { journal.read() }
            book.restore(restored.getOrDefault(emptyList()), restored.isFailure)
            var previous: List<ModelCall>? = null
            book.state.collect { snapshot ->
                // A corrupt/unreadable journal is not replaced with an empty history just because Settings opened.
                if (snapshot.calls == previous || snapshot.calls.isEmpty()) return@collect
                previous = snapshot.calls
                val saved = runCatching { journal.save(snapshot.calls) }.isSuccess
                book.storageIssue(!saved)
            }
        }
    }
}

internal class ModelJournal(private val file: File) {
    fun read(): List<ModelCall> {
        if (!file.isFile) return emptyList()
        require(file.length() <= 512 * 1_024)
        return Json.decodeFromString<List<ModelCall>>(file.readText()).take(CallBook.LIMIT)
    }
    fun save(calls: List<ModelCall>) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(Json.encodeToString(kotlinx.serialization.builtins.ListSerializer(ModelCall.serializer()), calls.take(CallBook.LIMIT)))
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}

/** Gemini Live has no per-turn request ID. Count only observed model turns and reports attached to that turn's
 * own content/completion envelope. An unscoped usage frame between turns must never be attributed by guesswork. */
internal class GeminiVoiceReceipt(private val book: CallBook = ModelAnalytics.book) {
    private var id: Long? = null
    private var usage = AiUsage()
    private var closed = false
    @Synchronized fun frame(model: String, output: Boolean, counts: kotlinx.serialization.json.JsonObject?) {
        if (closed) return
        if (output && id == null) id = book.begin(UsageProvider.GEMINI, model, UsageTag(UsageFeature.VOICE, UsageOrigin.USER))
        if (id != null && counts != null) usage = AiUsage.gemini(counts, usage)
    }
    @Synchronized fun end(outcome: CallOutcome, closing: Boolean = false) {
        if (closing) closed = true
        id?.let { book.end(it, outcome, usage) }; id = null; usage = AiUsage()
    }
}

internal data class ReportedCount(val amount: Long?, val reports: Int)
internal class CallSummary(rows: List<ModelCall>) {
    val finished = rows.filter { it.outcome != CallOutcome.RUNNING }
    val count = finished.size
    val completed = finished.count { it.outcome == CallOutcome.OK }
    val failures = finished.count { it.outcome == CallOutcome.ERROR }
    val stopped = finished.count { it.outcome == CallOutcome.STOPPED }
    val interrupted = finished.count { it.outcome == CallOutcome.INTERRUPTED }
    val knownOutcomes = completed + failures
    val failureRate = if (knownOutcomes == 0) null else failures.toDouble() / knownOutcomes
    val meanMs = finished.mapNotNull { it.ms }.let { if (it.isEmpty()) null else it.sum() / it.size }
    fun count(field: (AiUsage) -> Int?): ReportedCount = finished.mapNotNull { field(it.usage) }.let { values ->
        ReportedCount(values.takeIf { it.isNotEmpty() }?.sumOf { it.toLong() }, values.size)
    }
}
