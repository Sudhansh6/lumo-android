package com.sudhansh6.lumo

import android.app.Activity
import android.app.KeyguardManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File

@kotlinx.serialization.Serializable
public enum class MindSource { NOTIFICATION, CALENDAR, NOTE, ASK, IMPORT, CONTROLS, LEARNED }
public enum class MindMemoryStatus { SUGGESTED, CONFIRMED }
public enum class MindSkillStatus { SUGGESTED, CONFIRMED, DISABLED }
public enum class MindAgentRole { PLANNER, WATCHERS, CURATOR, EXECUTOR }
public enum class MindAgentState { IDLE, RUNNING, WAITING_FOR_YOU, PAUSED }

public data class MindMemory(val id: String, val title: String, val text: String, val source: MindSource,
    val createdAtMillis: Long, val updatedAtMillis: Long, val expiresAtMillis: Long?, val confidence: Double, val status: MindMemoryStatus)
public data class MindSkill(val id: String, val title: String, val trigger: String, val status: MindSkillStatus,
    val lastRunAtMillis: Long?, val lastOutcome: String?, val successCount: Int, val failureCount: Int, val disabledReason: String?,
    val steps: List<String> = emptyList())
public data class MindFile(val relativePath: String, val sizeBytes: Long, val isDirectory: Boolean, val readOnly: Boolean)
public data class MindAgent(val role: MindAgentRole, val state: MindAgentState, val title: String, val statusSentence: String, val changedAtMillis: Long)
public data class MindReadModel(val learningPaused: Boolean, val memories: List<MindMemory>, val skills: List<MindSkill>,
    val files: List<MindFile>, val agents: List<MindAgent>, val advancedLearningEnabled: Boolean = false,
    val pendingCount: Int = 0, val silentDays: Int = 0, val silentRoutineHidden: Boolean = false,
    val recentSignal: MindSignal? = null)
public data class MindSignal(val source: MindSource, val atMillis: Long)

public data class MindLocalContext(val system: String, val memories: List<MindMemory>, val skills: List<MindSkill>)
public enum class MindRunResult { COMPLETED, FAILED, NOT_AVAILABLE }

/** Local-only boundary for Settings, Planner, Curator and Executor. */
object MindRuntime {
    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutations = Mutex()
    private val executions = Mutex()
    @Volatile private var curatorAt = 0L
    @Volatile private var curatorRunning = false
    @Volatile private var executing = false
    private val revision = MutableStateFlow(0L)
    @Volatile private var watcher = WatcherState(false, 0L)
    private data class WatcherState(val running: Boolean, val at: Long)
    private data class Run(val id: String, val skill: String, val state: String, val at: Long)

    internal fun refresh() { revision.update { it + 1 } }

    internal fun recordEvent(context: Context, type: String, at: Long) {
        // The Mind boundary accepts an allowlisted topic and a timestamp, never the event payload.
        if (type == MindFiles.SILENT_EVENT && !unlocked(context)) return
        if (runCatching { MindFiles.recordEvent(context.filesDir, type, at) }.getOrDefault(false)) refresh()
    }

    internal fun rememberSequence(context: Context, steps: List<MindStep>) {
        if (steps.size < 2 || !unlocked(context)) return
        val app = context.applicationContext
        val id = UUID.randomUUID().toString()
        val at = System.currentTimeMillis()
        jobs.launch {
            safely {
                val root = MindFiles.readyRoot(app.filesDir)
                if (MindSkills.record(root, id, at, steps)) {
                    MindSkills.offer(root, System.currentTimeMillis())
                    refresh()
                }
            }
        }
    }

    internal fun setWatching(running: Boolean) {
        watcher = WatcherState(running, System.currentTimeMillis())
        refresh()
    }

    internal fun prepare(context: Context) {
        runCatching {
            val now = ZonedDateTime.now()
            val tonight = now.toLocalDate().atTime(23, 0).atZone(now.zone).let { if (it.isAfter(now)) it else it.plusDays(1) }
            val work = PeriodicWorkRequestBuilder<MindCuratorWorker>(1, TimeUnit.DAYS, 2, TimeUnit.HOURS)
                .setInitialDelay(tonight.toInstant().toEpochMilli() - now.toInstant().toEpochMilli(), TimeUnit.MILLISECONDS)
                .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiredNetworkType(NetworkType.NOT_REQUIRED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("lumo-mind-curator", ExistingPeriodicWorkPolicy.KEEP, work)
        }
        runCatching {
            MindFiles.initialize(context.filesDir)
            val stamp = MindFiles.docsStamp(context.filesDir)
            val version = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
            if (stamp.isFile && stamp.readText() == version) return@runCatching
            val docs = mutableMapOf<String, String>()
            fun collect(relative: String) {
                val asset = if (relative.isEmpty()) "docs" else "docs/$relative" // bundled by the bundleDocs task
                if (relative.endsWith(".md")) docs[relative] = context.assets.open(asset).bufferedReader().use { it.readText() }
                else for (name in context.assets.list(asset).orEmpty()) collect(if (relative.isEmpty()) name else "$relative/$name")
            }
            collect("")
            MindFiles.replaceDocs(context.filesDir, docs)
            MemoryStore.writeAtomically(stamp, version)
        }
        refresh()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(context: Context): Flow<MindReadModel> = revision.transformLatest {
        // Also recompute TTL and abandoned runs while the Settings view is actually collecting.
        while (true) {
            val model = snapshot(context)
            emit(model)
            val wait = model.memories.mapNotNull { it.expiresAtMillis }.minOrNull()?.minus(System.currentTimeMillis()) ?: 30_000L
            delay(wait.coerceIn(1L, 30_000L))
        }
    }

    suspend fun snapshot(context: Context): MindReadModel = withContext(Dispatchers.IO) {
        if (!unlocked(context)) return@withContext MindReadModel(true, emptyList(), emptyList(), emptyList(), emptyList())
        val files = context.filesDir
        val now = System.currentTimeMillis()
        val content = runCatching { MindFiles.content(files, now) }.getOrElse { MindFiles.Content(true, emptyList(), emptyList(), emptyList()) }
        MindReadModel(content.paused, content.memories, content.skills, content.files, agents(files, now, content.paused), MindFiles.ADVANCED_LEARNING_ENABLED,
            content.pendingCount, content.silentDays, content.silentRoutineHidden, content.recentSignal)
    }

    /** Commit just this command; don't run a semantic merge or other queued work for an explicit request. */
    internal suspend fun requestMemory(context: Context, text: String): String = withContext(Dispatchers.IO) {
        val at = System.currentTimeMillis()
        mutations.withLock {
            if (!unlocked(context)) return@withLock "Unlock your phone to change a memory."
            val files = context.filesDir
            safely {
                if (MindFiles.learningPaused(files)) return@safely "Learning is paused in Settings → Lumo’s mind."
                val c = MindLearning.request(text, at) ?: return@safely "Nothing saved. Try “Remember that I prefer tea for breakfast.”"
                if (guardedLocalText(context, text) != text) return@safely "Nothing saved from that request."
                if (!unlocked(context)) return@safely "Unlock your phone to change a memory."
                val key = MindFiles.stage(files, c) ?: return@safely "No memory changed."
                val (decision, id) = MindFiles.consolidate(files, key, c, at)
                refresh()
                // The file is authoritative. The nightly review can repair a missing search row.
                if (id != null) safely {
                    if (decision == MindDecision.DELETE) SearchIndex.delete(context, MindLearning.mindId(id))
                    else MindFiles.activeMemories(files, at).find { it.id == id }?.let { MindLearning.index(context, it, null) }
                }
                when (decision) {
                    MindDecision.ADD, MindDecision.UPDATE -> "Saved in Settings → Lumo’s mind → Memories."
                    MindDecision.DELETE -> "Forgot that memory."
                    MindDecision.NOOP -> if (c.forget) "No matching memory changed." else "No memory changed."
                }
            } ?: "Couldn’t finish the memory request on this phone."
        }
    }

    suspend fun setLearningPaused(context: Context, paused: Boolean) = change(context, Unit) {
        if (paused && !MindFiles.learningPaused(it)) MindMemoryJobs.revoke(context)
        MindFiles.setPaused(it, paused)
    }
    suspend fun forgetSource(context: Context, source: MindSource): Int = change(context, 0) { files ->
        val calendar = if (source == MindSource.CALENDAR) ContextStore.calendarEventIds(context) else null
        val removed = MindFiles.forgetSourceIds(files, source, calendarIds = calendar)
        val live = MindFiles.activeMemories(files, System.currentTimeMillis()).map { MindLearning.mindId(it.id) }.toSet()
        SearchIndex.removeStaleMindRows(context, live)
        removed.size
    }
    /** Structured output of the main agent, never interpreted as an explicit Ask command. */
    internal suspend fun learn(context: Context, memory: LearnedMemory): Boolean = change(context, false) { files ->
        val at = System.currentTimeMillis()
        val candidate = MindCandidate(memory.id, memory.category, memory.title, memory.text, MindSource.LEARNED, at, confidence = .9)
        val staged = MindFiles.stage(files, candidate)
        if (staged == null) false else {
            MindFiles.consolidate(files, staged, candidate, at)
            MindFiles.activeMemories(files, at).firstOrNull { it.id == memory.id }?.let { MindLearning.index(context, it, null) }
            true
        }
    }

    suspend fun editMemory(context: Context, id: String, text: String): Boolean = putMemory(context, id, text, false)
    suspend fun confirmMemory(context: Context, id: String): Boolean = putMemory(context, id, null, true)

    private suspend fun putMemory(context: Context, id: String, text: String?, confirm: Boolean): Boolean = change(context, false) {
        val now = System.currentTimeMillis()
        MindFiles.editMemory(it, id, text, confirm, now).also { changed ->
            if (changed) MindFiles.activeMemories(it, now).firstOrNull { memory -> memory.id == id }?.let { memory ->
                MindLearning.index(context, memory, null)
            }
        }
    }

    suspend fun deleteMemory(context: Context, id: String): Boolean = change(context, false) {
        MindFiles.deleteMemory(it, id).also { deleted -> if (deleted) SearchIndex.delete(context, MindLearning.mindId(id)) }
    }
    internal suspend fun readFile(context: Context, path: String): String? = withContext(Dispatchers.IO) {
        if (unlocked(context)) safely { MindFiles.readFile(context.filesDir, path) } else null
    }

    suspend fun editSystemFile(context: Context, path: String, text: String): Boolean = change(context, false) { MindFiles.editSystem(it, path, text) }
    suspend fun deleteSkill(context: Context, id: String): Boolean = change(context, false) { MindFiles.deleteSkill(it, id) }
    suspend fun confirmSkill(context: Context, id: String): Boolean = change(context, false) { MindSkills.approve(MindFiles.readyRoot(it), id) }
    suspend fun editSkillTitle(context: Context, id: String, title: String): Boolean = change(context, false) { MindSkills.rename(MindFiles.readyRoot(it), id, title) }

    internal suspend fun consolidateNow(context: Context): String = MindMemoryJobs.requestFromClient(context)

    internal suspend fun reviewForJob(context: Context, epoch: Long): MindConsolidation? = withContext(Dispatchers.IO) {
        mutations.withLock {
            if (!unlocked(context) || MindFiles.learningPaused(context.filesDir) ||
                MindMemoryJobs.epoch(context) != epoch) return@withLock null
            curatorRunning = true
            refresh()
            try { safely { MindLearning.curate(context) } }
            finally { curatorRunning = false; curatorAt = System.currentTimeMillis(); refresh() }
        }
    }

    /** Pass the foreground activity from an explicit Run click; confirmation never calls this. */
    suspend fun runSkill(activity: Activity, id: String): MindRunResult = withContext(Dispatchers.Main.immediate) {
        if (!foreground(activity) || !executions.tryLock()) return@withContext MindRunResult.NOT_AVAILABLE
        try {
            val files = activity.filesDir
            val plan = withContext(Dispatchers.IO) { safely { MindSkills.plan(MindFiles.readyRoot(files), id) } }
                ?: return@withContext MindRunResult.NOT_AVAILABLE
            if (!foreground(activity)) return@withContext MindRunResult.NOT_AVAILABLE
            executing = true
            refresh()
            val succeeded = plan.all { step -> foreground(activity) && step.execute(activity) }
            withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                safely {
                    mutations.withLock {
                        val at = System.currentTimeMillis()
                        MindSkills.finish(MindFiles.readyRoot(files), id, succeeded, at)
                        MindFiles.recordSkillRun(files, at, succeeded)
                    }
                }
            }
            if (succeeded) MindRunResult.COMPLETED else MindRunResult.FAILED
        } finally { executing = false; executions.unlock(); refresh() }
    }

    private fun foreground(activity: Activity) = unlocked(activity) && !activity.isFinishing &&
        (activity as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true

    /** For local prompt construction only. Never add this to a Gemini prompt or shared Search response. */
    internal suspend fun localContext(context: Context, query: String, limit: Int = 4): MindLocalContext = withContext(Dispatchers.IO) {
        val empty = MindLocalContext("", emptyList(), emptyList())
        if (!unlocked(context)) return@withContext empty
        safely {
            val files = context.filesDir
            val active = MindFiles.activeMemories(files, System.currentTimeMillis()).associateBy { it.id }
            val terms = query.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 && it !in filler }.distinct().take(10)
            val hits = if (terms.isEmpty()) emptyList() else SearchIndex.searchMind(context, terms.joinToString(" "), 32)
                .sortedByDescending { it.lexicalScore }.mapNotNull { active[it.id.removePrefix("mind:")] }.take(limit.coerceIn(0, 8))
            val skills = MindSkills.read(MindFiles.readyRoot(files)).filter { skill ->
                skill.status == MindSkillStatus.CONFIRMED && terms.any { token -> skill.title.contains(token, true) || skill.steps.any { it.contains(token, true) } }
            }.take(2)
            MindLocalContext(MindFiles.systemText(files), hits, skills)
        } ?: empty
    }

    /** Deliberate private recall: always re-read current eligible records and avoid a cloud fallback. */
    internal suspend fun recall(context: Context, text: String): String = withContext(Dispatchers.IO) {
        mutations.withLock {
            if (context.phoneLocked()) return@withLock "Unlock your phone to read your memories."
            val now = System.currentTimeMillis()
            val matches = safely {
                MindRecall.matching(text, MindFiles.activeMemories(context.filesDir, now), now)
            } ?: return@withLock "Couldn’t check saved memories."
            if (context.phoneLocked()) "Unlock your phone to read your memories." else MindRecall.summarize(matches)
        }
    }

    private val filler = setOf("what", "which", "when", "where", "does", "about", "remember", "your", "did", "the", "mine", "was", "you", "how", "can", "for", "and", "have", "know", "tell", "lumo")
    private fun unlocked(context: Context): Boolean = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

    private suspend fun <T> change(context: Context, denied: T, mutate: (File) -> T): T = withContext(Dispatchers.IO) {
        mutations.withLock {
            if (!unlocked(context)) return@withLock denied
            safely {
                mutate(context.filesDir).also {
                    refresh()
                    LumoBus.publish("mind.changed")
                }
            } ?: denied
        }
    }

    private suspend inline fun <T> safely(block: () -> T): T? = try { block() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { LumoLog.record(LogEvent.MIND_OP_FAILED); null }

    private fun agents(filesDir: File, now: Long, paused: Boolean): List<MindAgent> {
        val rows = OrchestratorStore.runs(filesDir, 100).map {
            Run(it.optString("id"), it.optString("skill"), it.optString("status"), it.optLong("at"))
        }.filter { it.id.isNotEmpty() }.distinctBy { it.id }
        val budgets = AgentSkillRegistry.skills.associate { it.name to it.budgetMillis }
        fun active(items: List<Run>): Run? = items.firstOrNull {
            it.state == "running" && it.at in (now - (budgets[it.skill] ?: 20_000L) - 10_000L)..now
        }
        val plans = rows.filter { it.skill == "ViewComposer" }
        val jobs = rows.filter { it.skill != "ViewComposer" }
        val waiting = OrchestratorStore.proposals(filesDir).firstOrNull { it.optString("status") == "pending" }
        val lastOutcome = AgentOutcomeStore.recent(filesDir, 1).firstOrNull()?.optLong("at") ?: 0L
        val observed = watcher
        return listOf(
            MindAgent(MindAgentRole.PLANNER, if (active(plans) != null) MindAgentState.RUNNING else MindAgentState.IDLE,
                "Plan your day", if (active(plans) != null) "Refreshing Home from current context." else "Waiting for the next Home refresh.", plans.firstOrNull()?.at ?: 0L),
            MindAgent(MindAgentRole.WATCHERS, if (observed.running) MindAgentState.RUNNING else MindAgentState.IDLE,
                "Watch for plans", if (observed.running) "Checking this update for a plan." else "Waiting for the next context update.", observed.at),
            MindAgent(MindAgentRole.CURATOR, when { paused -> MindAgentState.PAUSED; curatorRunning -> MindAgentState.RUNNING; else -> MindAgentState.IDLE }, "Organize memories",
                when { paused -> "Learning and episode recording are paused."; curatorRunning -> "Organizing memories on this phone."; else -> "Waiting for the nightly review while charging." }, curatorAt),
            MindAgent(MindAgentRole.EXECUTOR, when { waiting != null -> MindAgentState.WAITING_FOR_YOU; executing || active(jobs) != null -> MindAgentState.RUNNING; else -> MindAgentState.IDLE },
                "Run approved work", when { waiting != null -> "Waiting for you to review an action."; executing || active(jobs) != null -> "Finishing approved work on this phone."; else -> "Waiting for approved work." },
                waiting?.optLong("createdAt") ?: maxOf(jobs.firstOrNull()?.at ?: 0L, lastOutcome))
        ).sortedBy { it.state != MindAgentState.WAITING_FOR_YOU }
    }
}

class MindCuratorWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = if (MindMemoryJobs.enqueueNightly(applicationContext)) Result.success() else Result.retry()
}
