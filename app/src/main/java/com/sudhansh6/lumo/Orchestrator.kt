package com.sudhansh6.lumo

import android.content.Context
import android.media.MediaMetadataRetriever
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/** Capped local-only event, agent-run, and proposal history. */
object OrchestratorStore {
    private val lock = Any()

    fun recordEvent(filesDir: File, event: LumoEvent) = synchronized(lock) {
        val file = File(filesDir, "agents/events.jsonl")
        file.parentFile?.mkdirs()
        val payload = JSONObject()
        event.payload.filterKeys { it in EVENT_KEYS }.forEach { (key, value) -> payload.put(key, redact(value).take(160)) }
        appendCapped(file, JSONObject().put("type", event.type.take(80)).put("at", event.at).put("payload", payload).toString(), 250)
    }

    fun recordRun(filesDir: File, id: String, skill: String, status: String, summary: String, at: Long = System.currentTimeMillis()) = synchronized(lock) {
        val file = File(filesDir, "agents/runs.jsonl")
        file.parentFile?.mkdirs()
        appendCapped(file, JSONObject().put("id", id).put("skill", skill).put("status", status).put("summary", redact(summary).take(300)).put("at", at).toString(), 100)
        MindRuntime.refresh()
    }

    fun propose(filesDir: File, skill: String, title: String, body: String, actionKind: String = ActionPolicy.WEBSITE_WRITE): String = synchronized(lock) {
        require(ActionPolicy.decide(actionKind) == ActionDisposition.APPROVE) { "AUTO actions must be executed through OrchestratorRuntime" }
        val file = File(filesDir, "agents/proposals.json")
        file.parentFile?.mkdirs()
        val entries = readArray(file)
        val id = UUID.randomUUID().toString()
        entries.put(JSONObject().put("id", id).put("skill", skill).put("actionKind", actionKind).put("title", title.take(160)).put("body", redact(body).take(500)).put("status", "pending").put("createdAt", System.currentTimeMillis()))
        writeArrayCapped(file, entries, 100)
        MindRuntime.refresh()
        LumoBus.publish("agent.proposal", "id" to id, "skill" to skill)
        id
    }

    fun decide(filesDir: File, id: String, approved: Boolean) = synchronized(lock) {
        if (id.isBlank()) return@synchronized
        val file = File(filesDir, "agents/proposals.json")
        val entries = readArray(file)
        for (i in 0 until entries.length()) {
            val item = entries.optJSONObject(i) ?: continue
            if (item.optString("id") == id && item.optString("status") == "pending") {
                item.put("status", if (approved) "approved" else "dismissed")
                break
            }
        }
        writeArrayCapped(file, entries, 100)
        MindRuntime.refresh()
    }

    fun decide(id: String, approved: Boolean) { OrchestratorRuntime.context?.let { decide(it.filesDir, id, approved) } }

    fun events(filesDir: File, limit: Int = 30): List<JSONObject> = readLines(File(filesDir, "agents/events.jsonl"), limit)
    fun runs(filesDir: File, limit: Int = 20): List<JSONObject> = readLines(File(filesDir, "agents/runs.jsonl"), limit)
    fun proposals(filesDir: File, limit: Int = 30): List<JSONObject> {
        val array = readArray(File(filesDir, "agents/proposals.json"))
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }.takeLast(limit).reversed()
    }

    /** The only payload fields stored in agents/events.jsonl (metadata; never message text or titles). */
    val EVENT_KEYS = setOf("id", "key", "pkg", "kind", "category", "status", "eventCount", "within14days", "errorCode")

    /** Rewrites agents/events.jsonl line by line (null drops a line); false if it couldn't be rewritten. */
    fun rewriteEvents(filesDir: File, transform: (String) -> String?): Boolean = synchronized(lock) {
        rewriteLines(File(filesDir, "agents/events.jsonl"), transform)
    }

    private fun appendCapped(file: File, line: String, cap: Int) {
        file.appendText(line + "\n")
        val lines = file.readLines().takeLast(cap)
        file.writeText(lines.joinToString(separator = "", postfix = if (lines.isEmpty()) "" else "\n") { "$it\n" })
    }

    private fun readLines(file: File, limit: Int): List<JSONObject> = if (!file.isFile) emptyList() else runCatching {
        file.readLines().takeLast(limit).mapNotNull { runCatching { JSONObject(it) }.getOrNull() }.reversed()
    }.getOrDefault(emptyList())

    private fun readArray(file: File): JSONArray = if (file.isFile) runCatching { JSONArray(file.readText()) }.getOrDefault(JSONArray()) else JSONArray()
    private fun writeArrayCapped(file: File, source: JSONArray, cap: Int) {
        val trimmed = JSONArray()
        for (i in (source.length() - cap).coerceAtLeast(0) until source.length()) trimmed.put(source.getJSONObject(i))
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(trimmed.toString())
        if (!temp.renameTo(file)) { file.writeText(trimmed.toString()); temp.delete() }
    }

    private fun redact(value: String): String = value
        .replace(Regex("(?i)\\b(?:otp|verification|security|one[- ]time)\\s*(?:code|password)?\\s*[:#-]?\\s*\\d{4,8}\\b"), "[code redacted]")
        .replace(Regex("\\b\\d{6,8}\\b"), "[number redacted]")
}

object AgentSkillRegistry {
    data class Skill(val name: String, val topics: Set<String>, val budgetMillis: Long, val output: String)
    val skills = listOf(
        Skill("TranscribeSkill", setOf("note.saved"), 200_000, "transcript.ready"),
        Skill("TripPlannerSkill", setOf("note.saved", "transcript.ready", "context.web"), 20_000, "travel context summary"),
        Skill("CalendarPrepSkill", setOf("calendar.changed"), 15_000, "local calendar review"),
        Skill("MemorySkill", setOf("note.saved", "note.edited", "transcript.ready", "context.web"), 8_000, "memory review"),
        Skill("ViewComposer", emptySet(), 120_000, "Generated home view")
    )
}

object EventHeuristics {
    private val travelTerms = Regex("(?i)\\b(flight|airline|boarding|airport|hotel|trip|travel|booking|reservation|itinerary|train ticket|rental car|check[- ]?in)\\b")
    private val inboxTerms = Regex("(?i)\\b(ticket|booking|reservation|boarding|flight|hotel|train|otp|verification code|one[- ]time code|delivery|appointment)\\b")
    private val peopleTerms = Regex("(?i)\\b(meet|meeting|call|birthday|contact|family|friend|colleague|teammate|appointment)\\b")

    fun webRelevance(items: List<WebContextItem>): String {
        val text = items.joinToString(" ") { "${it.from} ${it.preview}" }
        return buildList {
            if (travelTerms.containsMatchIn(text)) add("plans")
            if (inboxTerms.containsMatchIn(text)) add("bookings")
            if (peopleTerms.containsMatchIn(text)) add("people")
        }.distinct().joinToString(",")
    }

    fun shouldEnsureFreshView(event: LumoEvent): Boolean = when (event.type) {
        "calendar.changed", "note.saved", "note.edited" -> true
        "context.web" -> event.payload["relevance"].orEmpty().split(',').any { it == "plans" || it == "bookings" }
        else -> false
    }

    fun targetSkills(event: LumoEvent, nowMillis: Long = System.currentTimeMillis()): List<String> {
        val text = listOf("title", "text", "body", "transcript", "summary").mapNotNull(event.payload::get).joinToString(" ").take(8000)
        return when (event.type) {
            "note.saved", "note.edited" -> buildList {
                val mediaType = event.payload["type"] ?: event.payload["kind"]
                val mediaPath = event.payload["path"].orEmpty()
                val mediaNote = event.type == "note.saved" && (mediaType.equals("voice", true) || mediaType.equals("video", true) || File(mediaPath).extension.lowercase() in setOf("m4a", "mp3", "wav", "mp4"))
                if (mediaNote) add("TranscribeSkill")
                if (travelTerms.containsMatchIn(text)) add("TripPlannerSkill")
                if (text.isNotBlank()) add("MemorySkill")
            }
            "transcript.ready" -> buildList {
                if (travelTerms.containsMatchIn(text)) add("TripPlannerSkill")
                add("MemorySkill")
            }
            "context.web" -> buildList {
                val relevance = event.payload["relevance"].orEmpty().split(',').toSet()
                if ("plans" in relevance || "bookings" in relevance) add("TripPlannerSkill")
                if ("people" in relevance) add("MemorySkill")
            }
            "calendar.changed" -> if (event.payload["within14days"] == "true" || event.payload["nextEventMillis"]?.toLongOrNull()?.let { it in nowMillis..(nowMillis + TimeUnit.DAYS.toMillis(14)) } == true) listOf("CalendarPrepSkill") else emptyList()
            else -> emptyList()
        }
    }
}

class DebounceGate(private val windowMillis: Long = 30_000) {
    private val lastRun = ConcurrentHashMap<String, Long>()
    fun allow(key: String, nowMillis: Long): Boolean {
        while (true) {
            val old = lastRun[key]
            if (old != null && nowMillis - old < windowMillis) return false
            if (old == null) {
                if (lastRun.putIfAbsent(key, nowMillis) == null) return true
            } else if (lastRun.replace(key, old, nowMillis)) return true
        }
    }
}

object OrchestratorRuntime {
    private const val NIGHTLY_VIEW_WORK = "lumo-nightly-view-composer"
    private const val CONTEXT_REVIEW_WORK = "lumo-context-review"
    private const val FRESH_VIEW_WORK = "lumo-view-composer-ensure"
    private const val REFRESH_VIEW_WORK = "lumo-view-composer-refresh"
    private const val GEMINI_PRIORITY = "gemini_priority"
    @Volatile var context: Context? = null
        private set
    private val gate = DebounceGate()
    private val scope = kotlinx.coroutines.CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var started = false

    private val homeWakes = Channel<Unit>(Channel.CONFLATED)
    private var homeLedger: LauncherMaintenance? = null

    @Synchronized private fun launcherLedger(app: Context): LauncherMaintenance =
        homeLedger ?: LauncherMaintenance(File(app.filesDir, "agents")).also { homeLedger = it }

    /** Connectors call this after committing evidence, before transient UI events. Off main. */
    internal fun sourceCommitted(context: Context) = requestHome(context.applicationContext, LauncherWake.SOURCE)

    private fun requestHome(app: Context, reason: LauncherWake) {
        try {
            launcherLedger(app).request(reason)
            homeWakes.trySend(Unit)
        } catch (error: Exception) {
            LumoLog.record(LogEvent.BRAIN_REQUEST_FAILED, failure = error)
        }
    }

    fun scheduleNightlyViewComposer(context: Context) {
        val now = ZonedDateTime.now()
        var next = now.toLocalDate().atTime(3, 0).atZone(now.zone)
        if (!next.isAfter(now)) next = next.plusDays(1)
        val constraints = Constraints.Builder().setRequiresBatteryNotLow(true).setRequiredNetworkType(NetworkType.CONNECTED).build()
        val request = PeriodicWorkRequestBuilder<AgentWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(Duration.between(now, next).toMillis(), TimeUnit.MILLISECONDS)
            .setConstraints(constraints)
            .setInputData(viewWorkData(ensureFresh = true, GeminiPriority.NIGHTLY))
            .build()
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork("lumo-nightly-brain")
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork("lumo-brain-refresh")
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(NIGHTLY_VIEW_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
        val review = PeriodicWorkRequestBuilder<AgentWorker>(30, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .setInputData(Data.Builder().putString("skill", "CalendarPrepSkill").build()).build()
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(CONTEXT_REVIEW_WORK, ExistingPeriodicWorkPolicy.KEEP, review)
    }

    fun ensureViewComposerFresh(context: Context) {
        val viewFile = File(context.filesDir, "view.json")
        val firstCompose = !viewFile.isFile || viewFile.length() == 0L
        val constraintBuilder = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED)
        if (!firstCompose) constraintBuilder.setRequiresBatteryNotLow(true)
        val request = OneTimeWorkRequestBuilder<AgentWorker>()
            .setConstraints(constraintBuilder.build())
            .setInputData(viewWorkData(ensureFresh = true, GeminiPriority.SIGNIFICANT))
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(FRESH_VIEW_WORK, ExistingWorkPolicy.KEEP, request)
    }

    fun requestViewComposer(context: Context) {
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val request = OneTimeWorkRequestBuilder<AgentWorker>()
            .setConstraints(constraints)
            .setInputData(viewWorkData(ensureFresh = false, GeminiPriority.USER))
            .build()
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork("lumo-brain-refresh")
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(REFRESH_VIEW_WORK, ExistingWorkPolicy.KEEP, request)
    }

    fun start(context: Context) {
        val app = context.applicationContext
        this.context = app
        LumoBus.attach(app)
        if (started) return
        synchronized(this) {
            if (started) return
            GeminiClient.attach(app)
            started = true
            val ledger = launcherLedger(app)
            val budget = HomeWakeBudget()
            scope.launch {
                requestHome(app, LauncherWake.START)
                for (wake in homeWakes) {
                    delay(250) // Startup and source bursts become one reconciliation, not one call per post.
                    while (true) {
                        try {
                            val state = ledger.state()
                            if (state.generation == state.completed || app.phoneLocked()) break
                            val remaining = budget.waitFor(state.reasons, android.os.SystemClock.elapsedRealtime(), state.quietBackoff)
                            if (remaining > 0) {
                                // A new config/arrival signal can preempt this wait. Recompute from the
                                // durable inbox without losing either the routine or the urgent reason.
                                withTimeoutOrNull(remaining) { homeWakes.receive() }
                                continue
                            }
                            if (app.phoneLocked()) break
                            budget.started(android.os.SystemClock.elapsedRealtime())
                            val result = MindDeviceRuntime.withLocalLease(app) {
                                ledger.runInMind(UiConfigStore.shared(app.filesDir),
                                    unlocked = { !app.phoneLocked() }, now = System::currentTimeMillis,
                                    step = {
                                        val reasons = ledger.state().active?.reasons.orEmpty().mapTo(linkedSetOf(), { MindBackbone.Trigger.home(it) })
                                        MindDeviceRuntime.localJobStep(app, it, trace = MindBackbone.Origin(MindBackbone.Client.HOME, reasons))
                                    }) { snapshot, batch ->
                                    if (batch.any { it == LauncherWake.CONFIG || it == LauncherWake.START || it == LauncherWake.CLOCK || it == LauncherWake.HEARTBEAT }) {
                                        AuthoredConnectors.reconcile(app, snapshot.config)
                                        MessageReaders.reconcile(app, snapshot.config)
                                    }
                                    val active = checkNotNull(ledger.state().active)
                                    HomeRefresh.reconcile(app, snapshot.config, batch,
                                        MindReasoning.backgroundPlan(active.id, active.created))
                                }
                            }
                            if (result != LauncherMaintenance.Progress.ADVANCED) break
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            LumoLog.record(LogEvent.BRAIN_REQUEST_FAILED, failure = error)
                            break // Keep pending; the next wake retries. Never spin on an error.
                        }
                    }
                }
            }
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                LumoBus.events.collect { rawEvent ->
                    val context = this@OrchestratorRuntime.context ?: return@collect
                    if (!MindSourceEvidence.topic(rawEvent.type) &&
                        budget.shouldSignal(rawEvent.type, android.os.SystemClock.elapsedRealtime()))
                        LauncherWake.from(rawEvent.type)?.let { requestHome(context, it) }
                    if (rawEvent.type == "screen.on" || rawEvent.type == "screen.changed" && !context.phoneLocked())
                        homeWakes.trySend(Unit) // Reconsider an already queued job; do not invent another clock event.
                    MindRuntime.recordEvent(context, rawEvent.type, rawEvent.at)
                    val event = when (rawEvent.type) {
                        "note.saved", "note.edited" -> enrichNoteEvent(context, rawEvent)
                        "context.web" -> enrichWebEvent(context, rawEvent)
                        else -> rawEvent
                    }
                    if (EventHeuristics.shouldEnsureFreshView(event)) BrainScheduler.ensureFresh(context)
                    EventHeuristics.targetSkills(event).forEach { skill ->
                        if (skill == "TranscribeSkill" || gate.allow(skill, event.at)) enqueue(context, skill, event)
                    }
                }
            }
            scope.launch {
                MindRuntime.prepare(app)
                AgentOutcomeStore.resolveLegacySafeProposals(app.filesDir)
                catchUpTranscriptions(app)
            }
        }
    }

    suspend fun performAction(
        filesDir: File,
        skill: String,
        actionKind: String,
        title: String,
        approvalBody: String,
        groupKey: String = "$actionKind:$skill",
        undoTargets: List<String> = emptyList(),
        apply: suspend () -> AppliedAction?
    ): Boolean {
        if (ActionPolicy.decide(actionKind) == ActionDisposition.APPROVE) {
            OrchestratorStore.propose(filesDir, skill, title, approvalBody, actionKind)
            return false
        }
        val result = apply() ?: return true
        AgentOutcomeStore.record(filesDir, actionKind, skill, title, result.summary, groupKey, result.undoTargets.ifEmpty { undoTargets })
        return true
    }

    private fun enrichNoteEvent(context: Context, event: LumoEvent): LumoEvent {
        if (event.payload["text"].orEmpty().isNotBlank()) return event
        val text = ContextStore.noteText(context, event.payload["id"], event.payload["path"])
        return if (text.isBlank()) event else event.copy(payload = event.payload + ("text" to text))
    }

    private fun enrichWebEvent(context: Context, event: LumoEvent): LumoEvent {
        val connector = event.payload["connector"]?.takeIf(WebSourceIds::isSafe) ?: return event
        if (event.payload["removed"] == "true" || (event.payload["count"]?.toIntOrNull() ?: 0) <= 0 ||
            WebSources.get(context, connector)?.state != WebSourceState.SYNCED) return event
        val now = event.at
        val items = ContextStore.webItems(context, connector).filter { it.ts in (now - TimeUnit.DAYS.toMillis(30))..now }.take(100)
        val relevance = EventHeuristics.webRelevance(items)
        return event.copy(payload = event.payload + ("relevance" to relevance))
    }

    private fun enqueue(context: Context, skill: String, event: LumoEvent) {
        val data = Data.Builder().putString("skill", skill).putString("topic", event.type)
        event.payload.forEach { (key, value) -> if (key in setOf("type", "kind", "id", "path", "key", "connector", "count", "within14days", "nextEventMillis", "eventCount")) data.putString("event_$key", value.take(400)) }
        val builder = OneTimeWorkRequestBuilder<AgentWorker>().setInputData(data.build())
        val workName: String
        val policy: ExistingWorkPolicy
        if (skill == "TranscribeSkill") {
            val path = event.payload["path"].orEmpty().takeIf(String::isNotBlank) ?: return
            workName = transcriptionWorkName(path)
            policy = ExistingWorkPolicy.KEEP
            builder.setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        } else {
            workName = "lumo-agent-$skill"
            policy = ExistingWorkPolicy.KEEP
        }
        WorkManager.getInstance(context).enqueueUniqueWork(workName, policy, builder.build())
    }

    fun scheduleTranscriptionRetry(context: Context, path: String, delayMillis: Long) {
        val type = if (File(path).extension.equals("mp4", true)) "video" else "voice"
        val request = OneTimeWorkRequestBuilder<AgentWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(delayMillis.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            .setInputData(Data.Builder().putString("skill", "TranscribeSkill").putString("event_path", path).putString("event_type", type).build())
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(transcriptionWorkName(path), ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    private fun transcriptionWorkName(path: String): String {
        val key = path.filter { it.isLetterOrDigit() || it in "-_ ." }.replace(" ", "").take(96)
        return "lumo-transcribe-$key"
    }

    fun catchUpTranscriptions(context: Context) {
        val root = context.filesDir.canonicalFile
        ContextStore.noteMedia(context).forEach { note ->
            val source = runCatching { File(root, note.path).canonicalFile }.getOrNull() ?: return@forEach
            if (!source.path.startsWith(root.path + File.separator) || !source.isFile) return@forEach
            val transcript = File(source.parentFile, source.nameWithoutExtension + ".txt")
            if (transcript.isFile && transcript.length() > 0L) return@forEach
            if (!TranscriptionStateMachine.shouldQueue(TranscriptionStateStore.read(source), System.currentTimeMillis())) return@forEach
            val path = source.relativeTo(root).invariantSeparatorsPath
            enqueue(context, "TranscribeSkill", LumoEvent("note.saved", mapOf("type" to note.kind, "kind" to note.kind, "id" to note.id, "path" to path)))
        }
    }

    private fun viewWorkData(ensureFresh: Boolean, priority: GeminiPriority): Data = Data.Builder()
        .putString("skill", "ViewComposer").putBoolean("ensure_fresh", ensureFresh)
        .putString(GEMINI_PRIORITY, priority.name).build()

    internal fun viewPriority(data: Data): GeminiPriority = when (data.getString(GEMINI_PRIORITY)) {
        GeminiPriority.USER.name -> GeminiPriority.USER
        GeminiPriority.SIGNIFICANT.name -> GeminiPriority.SIGNIFICANT
        else -> if (data.getBoolean("ensure_fresh", false)) GeminiPriority.NIGHTLY else GeminiPriority.USER
    }

    fun stopForTests() { scope.cancel(); started = false; context = null }
}

class AgentWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = agentSemaphore.withPermit {
        val skill = inputData.getString("skill") ?: return@withPermit Result.failure()
        if (skill == "ViewComposer" && inputData.getBoolean("ensure_fresh", false)) {
            val needsRefresh = try {
                withContext(Dispatchers.IO) { ContextBuilder.needsRefresh(applicationContext) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                true
            }
            if (!needsRefresh) return@withPermit Result.success()
        }
        val id = UUID.randomUUID().toString()
        val started = System.currentTimeMillis()
        OrchestratorStore.recordRun(applicationContext.filesDir, id, skill, "running", "Started")
        return@withPermit try {
            val budget = AgentSkillRegistry.skills.firstOrNull { it.name == skill }?.budgetMillis ?: 20_000L
            withTimeout(budget) { withContext(Dispatchers.IO) { runSkill(skill) } }
            val elapsed = System.currentTimeMillis() - started
            OrchestratorStore.recordRun(applicationContext.filesDir, id, skill, "complete", "Finished in ${elapsed}ms", System.currentTimeMillis())
            Result.success()
        } catch (_: TimeoutCancellationException) {
            OrchestratorStore.recordRun(applicationContext.filesDir, id, skill, "failed", "Budget exceeded", System.currentTimeMillis())
            if (skill in setOf("TranscribeSkill", "ViewComposer")) Result.failure() else Result.success()
        } catch (cancelled: CancellationException) {
            OrchestratorStore.recordRun(applicationContext.filesDir, id, skill, "cancelled", "Cancelled", System.currentTimeMillis())
            throw cancelled
        } catch (_: Exception) {
            OrchestratorStore.recordRun(applicationContext.filesDir, id, skill, "failed", "Failed", System.currentTimeMillis())
            if (skill in setOf("TranscribeSkill", "ViewComposer")) Result.failure() else Result.success()
        }
    }

    private suspend fun runSkill(skill: String) {
        val files = applicationContext.filesDir
        when (skill) {
            "TranscribeSkill" -> {
                val path = inputData.getString("event_path").orEmpty()
                val mediaKind = inputData.getString("event_type")?.lowercase()?.takeIf { it in setOf("voice", "video") }
                    ?: if (File(path).extension.equals("mp4", true)) "video" else "voice"
                OrchestratorRuntime.performAction(files, skill, ActionPolicy.TRANSCRIPTION, "Transcribed a $mediaKind note", "Transcript saved locally.", "transcription:$mediaKind") {
                    transcribeNote(files)
                }
            }
            "InboxTriageSkill" -> Unit // Legacy queued work: the single local notification cascade owns triage now.
            "TripPlannerSkill" -> OrchestratorRuntime.performAction(files, skill, ActionPolicy.SUMMARY, "Found travel context", "Lumo noticed a travel-related detail for planning.", "travel-context") {
                AppliedAction("Reviewed travel-related context; no booking or external data was changed.")
            }
            "MemorySkill" -> OrchestratorRuntime.performAction(files, skill, ActionPolicy.ANALYZE_CONTEXT, "Reviewed a recent note", "Lumo checked the note for useful context.", "memory-review") {
                AppliedAction("Reviewed a recent note; durable memory changes are handled by the local Curator.")
            }
            "ViewComposer" -> {
                val action = ActionPolicy.HOME_VIEW_UPDATE
                if (ActionPolicy.decide(action) == ActionDisposition.APPROVE) {
                    OrchestratorStore.propose(files, skill, "Refresh Home", "Refresh the generated home view.", action)
                } else {
                    val priority = OrchestratorRuntime.viewPriority(inputData)
                    val origin = homeUsageTag(priority).origin
                    when (BrainRunner.run(applicationContext, inputData.getBoolean("ensure_fresh", false), priority, origin,
                        reasoningPlan = MindReasoning.workerPlan(applicationContext, id, runAttemptCount, origin))) {
                        BrainRunStatus.UPDATED -> AgentOutcomeStore.record(files, action, skill, "Updated Home", "Refreshed the generated view from current context.", "home-view", listOf("view.json", "view/current.json", "view/current.html"))
                        BrainRunStatus.SKIPPED -> Unit
                        BrainRunStatus.KEPT_LAST_GOOD -> error("Kept the previous Home view")
                    }
                }
            }
        }
    }

    private suspend fun transcribeNote(files: File): AppliedAction? {
        val relative = inputData.getString("event_path") ?: return null
        val root = files.canonicalFile
        val media = runCatching { File(root, relative).canonicalFile }.getOrNull() ?: return null
        if (!media.path.startsWith(root.path + File.separator) || media.extension.lowercase() !in setOf("m4a", "mp3", "wav", "mp4") || !media.isFile) return null
        val now = System.currentTimeMillis()
        val previous = TranscriptionStateStore.read(media)
        if (!TranscriptionStateMachine.shouldQueue(previous, now)) return null
        val attempts = previous?.attempts ?: 0
        val transcriptFile = File(media.parentFile, media.nameWithoutExtension + ".txt")
        val transcriptPath = transcriptFile.relativeTo(files).invariantSeparatorsPath
        return try {
            if (transcriptFile.isFile && transcriptFile.length() > 0L) {
                NoteStore.transcriptReady(applicationContext, transcriptPath, transcriptFile.readText())
                TranscriptionStateStore.write(media, TranscriptionStateMachine.success(attempts, now))
                return null
            }
            val duration = mediaDurationMillis(media)
            if (media.length() < TranscriptionStateMachine.MIN_MEDIA_BYTES || duration != null && duration < TranscriptionStateMachine.MIN_DURATION_MS) {
                TranscriptionStateStore.write(media, TranscriptionStateMachine.noSpeech(attempts, now))
                return null
            }
            val transcript = SpeechEngine.transcribe(applicationContext, media)
            val callAttempts = attempts + 1
            if (transcript.text.isBlank()) {
                TranscriptionStateStore.write(media, TranscriptionStateMachine.noSpeech(callAttempts, System.currentTimeMillis()))
                return null
            }
            transcript.save(media)
            // Index the complete sidecar now; neither Notes nor the camera review needs to be open.
            NoteStore.transcriptReady(applicationContext, transcriptPath, transcript.text)
            TranscriptionStateStore.write(media, TranscriptionStateMachine.success(callAttempts, System.currentTimeMillis()))
            LumoBus.publish("transcript.ready", "path" to transcriptPath, "text" to transcript.text.take(4000))
            AppliedAction("Saved the transcript beside the note.", listOf(transcriptPath))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            val at = System.currentTimeMillis()
            val retryAt = TranscriptionStateMachine.localRetryAt(attempts, at)
            saveTranscriptionFailure(media, relative, TranscriptionStateMachine.failure(attempts, "transcription_error", at, retryAt))
            null
        }
    }

    private fun saveTranscriptionFailure(media: File, path: String, state: TranscriptionState) {
        TranscriptionStateStore.write(media, state)
        if (state.retryAfterAt < Long.MAX_VALUE && state.attempts < TranscriptionStateMachine.MAX_ATTEMPTS) {
            OrchestratorRuntime.scheduleTranscriptionRetry(applicationContext, path, state.retryAfterAt - state.at)
        }
    }

    private fun mediaDurationMillis(media: File): Long? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(media.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        } finally { retriever.release() }
    }.getOrNull()

    companion object { private val agentSemaphore = Semaphore(2) }
}

