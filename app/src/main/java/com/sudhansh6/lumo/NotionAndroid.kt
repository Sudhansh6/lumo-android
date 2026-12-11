package com.sudhansh6.lumo

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

/*
 * Notion sync on the phone: the token (Keystore-encrypted, never logged or shown), the state file (ids and hashes,
 * no text), the real remote, the page store, and when runs happen: every ~7 minutes on Wi‑Fi while charging,
 * every 5 minutes while Notes is open, ~20 s after an edit (any network, retried with backoff when offline),
 * and on "Sync now". One run at a time. Notion text goes only to notes storage and the local search index.
 */
internal object NotionStore {
    private const val DIR = "notion"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    private fun dir(context: Context) = File(context.filesDir, DIR).apply { mkdirs() }

    fun token(context: Context): String? = File(dir(context), "token").takeIf(File::isFile)
        ?.let { SettingsStore.decryptContextRecord(it.readText().trim()) }?.takeIf(String::isNotBlank)

    fun linked(context: Context) = File(dir(context), "token").isFile

    // The single-page grant is invisible to every workspace-sync worker. A full Sources connection can
    // also authorize this reader, but a work-only connection never escalates to two-way sync.
    private fun workOnlyFile(c: Context) = File(c.noBackupFilesDir, "notion-work-read.enc")
    private fun workRecord(c: Context) = if (linked(c)) File(dir(c), "token") else workOnlyFile(c)
    fun workLinked(c: Context) = workRecord(c).isFile
    fun workToken(c: Context) = workRecord(c).takeIf(File::isFile)?.let {
        SettingsStore.decryptContextRecord(it.readText().trim())?.takeIf(String::isNotBlank)
    }
    @Synchronized fun saveWorkGrant(c: Context, secret: String, expected: Long) {
        check(!linked(c) && SavedNotionStore.blocked(c) == null && SavedNotionStore.generation.value == expected)
        val encrypted = SettingsStore.encryptContextRecord(secret.trim())
        SavedNotionStore.forget(c)
        atomic(workOnlyFile(c), encrypted)
    }

    /** Identity of the encrypted connection record, not a token or a workspace name. Rotates on every link. */
    internal fun connectionStamp(context: Context): String? = workRecord(context).takeIf(File::isFile)
        ?.let { SavedNotionStore.digest(it.readBytes()) }

    @Synchronized fun saveToken(context: Context, token: String) {
        SavedNotionStore.forget(context)
        atomic(File(dir(context), "token"), SettingsStore.encryptContextRecord(token.trim()))
        workOnlyFile(context).delete()
    }

    /** Unlink: the token and the sync state go; synced pages stay in Notes. */
    @Synchronized fun unlink(context: Context) {
        SavedNotionStore.forget(context)
        workOnlyFile(context).delete()
        File(dir(context), "token").delete()
        File(dir(context), "state.json").delete()
    }

    /** Local-only writers must fail closed on an unreadable mapping; never substitute an empty state on corruption. */
    fun mappedPageIds(context: Context): Set<String> {
        val file = File(File(context.filesDir, DIR), "state.json")
        return if (!file.exists()) emptySet() else json.decodeFromString(NotionSyncState.serializer(), file.readText()).pages.mapTo(mutableSetOf()) { it.lumoId }
    }

    fun state(context: Context): NotionSyncState = File(dir(context), "state.json").takeIf(File::isFile)
        ?.let { runCatching { json.decodeFromString(NotionSyncState.serializer(), it.readText()) }.getOrNull() } ?: NotionSyncState()

    fun saveState(context: Context, state: NotionSyncState) = atomic(File(dir(context), "state.json"), json.encodeToString(NotionSyncState.serializer(), state))

    private fun atomic(target: File, text: String) {
        val temp = File(target.parentFile, target.name + ".tmp")
        temp.writeText(text)
        try { Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
        catch (_: Exception) { Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING) }
    }

    /** Whether a run is going (in this process); the row shows "Syncing…". */
    @Volatile var running = false
}

/** The page open on screen (NotesPages sets it): the sync merges it after it closes. */
internal object NotesShown {
    @Volatile var page: String? = null
}

internal class NotionAppRemote(private val context: Context, private val client: NotionClient) : NotionRemote, NotionWriter by NotionClientWriter(client) {
    override fun changed(since: String?): List<JsonObject> = client.changedPages(since)

    override fun page(id: String): JsonObject? = try { client.page(id) } catch (e: NotionException) { if (e.status == 404) null else throw e }

    override fun blocks(pageId: String): List<NotionNode> = tree(pageId, 0)

    private fun tree(id: String, depth: Int): List<NotionNode> = client.children(id).map { json ->
        val node = NotionNode(json)
        if (node.hasChildren && node.type in NotionBlocks.withChildren && depth < 6) NotionNode(json, tree(node.id, depth + 1)) else node
    }

    override fun createPage(parentId: String, title: String): String = client.createPage(parentId, title).str("id").orEmpty()

    override fun rename(id: String, title: String) = client.renamePage(id, title)

    /** Notion's file URLs expire within the hour: copied now under notes/media/notion, once per file. */
    override fun media(node: NotionNode): String? {
        val data = node.data
        val url = data.obj("file")?.str("url") ?: data.obj("external")?.str("url") ?: return null
        val path = url.substringBefore('?')
        val ext = path.substringAfterLast('/').substringAfterLast('.', "").lowercase().filter(Char::isLetterOrDigit).take(5).ifEmpty { if (node.type == "image") "png" else "bin" }
        val relative = "media/notion/${NotionIds.hex(node.id).take(12)}-${NotePageFormat.sha(path, 4)}.$ext"
        val target = File(File(context.filesDir, "notes"), relative)
        if (target.isFile) return relative
        return relative.takeIf { OkHttpNotionTransport.download(url, target) }
    }
}

internal class NotionAppPages(private val context: Context) : LumoPages {
    private val files get() = NotePageFiles(File(context.filesDir, "pages"))

    override fun all(): List<NotePage> = NoteStore.allPages(context)

    override fun save(page: NotePage, expected: NotePage?): Boolean {
        synchronized(NoteStore) {
            if (files.read(page.id)?.page != expected) return false
            if (page != expected) files.write(StoredPage(page, NotePageFormat.contentHash(page)))
        }
        if (page != expected) indexPage(context, page)
        return true
    }

    override fun edited(id: String): Boolean = synchronized(NoteStore) {
        files.read(id)?.let { it.importedHash == null || it.editedLocally } == true
    }

    override fun repair(before: List<NotePage>, after: List<NotePage>): Boolean {
        val retained = after.associateBy { it.id }
        val changed = after.filter { page -> before.firstOrNull { it.id == page.id } != page }
        val removed = before.filter { it.id !in retained }
        synchronized(NoteStore) { if (!files.repair(before, after)) return false }
        changed.forEach { indexPage(context, it) }
        removed.forEach { SearchIndex.delete(context, "page:${it.id}") }
        return true
    }
}

internal data class NotionSpaceChoice(val id: String, val title: String, val parentTitle: String? = null, val parentId: String? = null)
internal data class NotionSpaceChoices(val stamp: String, val rows: List<NotionSpaceChoice>, val selected: Set<String>)

internal object NotionSyncRunner {
    private val lock = Mutex()

    /** Discovery reads page metadata only. It never fetches blocks, creates spaces, or changes the selection. */
    suspend fun spaces(context: Context): NotionSpaceChoices = withContext(Dispatchers.IO) {
        val stamp = checkNotNull(NotionStore.connectionStamp(context))
        val token = checkNotNull(NotionStore.token(context))
        val live = NotionClient(OkHttpNotionTransport(token)).changedPages(null).filterNot { it.bool("archived") || it.bool("in_trash") }
        val titles = live.mapNotNull { page -> page.str("id")?.let { NotionIds.hex(it) to NotionSyncEngine.title(page) } }.toMap()
        val rows = live.mapNotNull { page ->
            val id = page.str("id")?.let(NotionIds::hex) ?: return@mapNotNull null
            val parent = NotionSyncEngine.parentOf(page)?.let(NotionIds::hex)
            NotionSpaceChoice(id, titles.getValue(id), parent?.let(titles::get), parent)
        }.distinctBy { it.id }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, NotionSpaceChoice::title).thenBy { it.parentTitle })
        check(NotionStore.linked(context) && NotionStore.connectionStamp(context) == stamp)
        val selected = NotionSyncEngine.rootSelection(NotionStore.state(context).spaceRoots, rows.associate { it.id to it.parentId })
        NotionSpaceChoices(stamp, rows, selected)
    }

    suspend fun chooseSpaces(context: Context, options: NotionSpaceChoices, selected: Set<String>): Boolean = lock.withLock {
        withContext(Dispatchers.IO) {
            synchronized(NotionStore) {
                if (!NotionStore.linked(context) || NotionStore.connectionStamp(context) != options.stamp ||
                    selected.any { id -> id !in options.selected && options.rows.none { it.id == id } }) return@synchronized false
                val state = NotionStore.state(context)
                val roots = NotionSyncEngine.rootSelection(selected, options.rows.associate { it.id to it.parentId })
                NotionStore.saveState(context, state.withSpaceRoots(roots))
                true
            }
        }
    }

    /** One run; saves state and announces counts only. Returns the report (null when not linked). */
    suspend fun run(context: Context): NotionRunReport? = lock.withLock {
        withContext(Dispatchers.IO) {
            val initial = NotionStore.state(context)
            if (initial.spaceRoots.isEmpty()) return@withContext null
            val stamp = NotionStore.connectionStamp(context)
            val token = NotionStore.token(context) ?: return@withContext null
            NotionStore.running = true
            LumoBus.publish("context.notion", "state" to "syncing")
            try {
                val client = NotionClient(OkHttpNotionTransport(token))
                val engine = NotionSyncEngine(NotionAppRemote(context, client), NotionAppPages(context), skip = { setOfNotNull(NotesShown.page) })
                val (state, report) = engine.run(initial)
                synchronized(NotionStore) {
                    if (!NotionStore.linked(context) || NotionStore.connectionStamp(context) != stamp) return@withContext null
                    NotionStore.saveState(context, state)
                }
                if (report.pagesSynced > 0) LumoBus.publish("notes.synced", "pages" to "${report.pagesSynced}")
                report
            } finally {
                NotionStore.running = false
                LumoBus.publish("context.notion", "state" to "idle")
            }
        }
    }
}

class NotionSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val report = NotionSyncRunner.run(applicationContext) ?: return Result.success()
        NotionScheduler.schedulePoll(applicationContext)
        val offline = report.error?.startsWith("Network:") == true || report.error?.contains("busy") == true
        // Unsent edits retry with backoff (WorkManager's, from 30 s) until online; other errors wait for the next poll.
        return if (report.pending > 0 && offline && inputData.getBoolean(KEY_PUSH, false) && runAttemptCount < 8) Result.retry() else Result.success()
    }

    companion object { const val KEY_PUSH = "push" }
}

object NotionScheduler {
    private const val POLL = "lumo-notion-poll"
    private const val NOW = "lumo-notion-now"
    private const val PUSH = "lumo-notion-push"
    const val NOTES_OPEN_MS = 5 * 60_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var started = false
    @Volatile private var lastNotesRun = 0L

    /** Process start: keep the poll chain alive and push Notes edits soon after they're saved. */
    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        if (NotionStore.linked(app)) schedulePoll(app)
        scope.launch {
            LumoBus.events.filter { it.type == "view.updated" && it.payload["source"] == "notes" }.collect { if (NotionStore.linked(app)) pushSoon(app) }
        }
    }

    /** The next background poll, ~7 minutes out, on Wi‑Fi while charging. */
    fun schedulePoll(context: Context) {
        val request = OneTimeWorkRequestBuilder<NotionSyncWorker>()
            .setInitialDelay(7, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresCharging(true).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(POLL, ExistingWorkPolicy.REPLACE, request)
    }

    /** "Sync now", setup, Notes opening: any network, after the run in progress. */
    fun syncNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<NotionSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** A saved edit: pushed ~20 s after typing stops (each edit restarts the wait); offline waits for a network. */
    fun pushSoon(context: Context) {
        val request = OneTimeWorkRequestBuilder<NotionSyncWorker>()
            .setInitialDelay(20, TimeUnit.SECONDS)
            .setInputData(androidx.work.Data.Builder().putBoolean(NotionSyncWorker.KEY_PUSH, true).build())
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(PUSH, ExistingWorkPolicy.REPLACE, request)
    }

    /** While Notes is on screen: sync now, then every 5 minutes (the caller cancels when Notes leaves). */
    suspend fun whileNotesOpen(context: Context) {
        if (!NotionStore.linked(context)) return
        while (true) {
            // Flipping tabs doesn't queue a run each time: at most one a minute from here.
            if (System.currentTimeMillis() - lastNotesRun > 60_000L) { lastNotesRun = System.currentTimeMillis(); syncNow(context) }
            delay(NOTES_OPEN_MS)
        }
    }

    fun unlink(context: Context) {
        WorkManager.getInstance(context).apply { cancelUniqueWork(POLL); cancelUniqueWork(NOW); cancelUniqueWork(PUSH) }
        NotionStore.unlink(context)
        LumoBus.publish("context.notion", "state" to "unlinked")
    }
}
